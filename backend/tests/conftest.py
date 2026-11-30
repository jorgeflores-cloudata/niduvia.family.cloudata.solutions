from pathlib import Path
import os
import sys
import uuid
import pytest
from fastapi.testclient import TestClient
from sqlalchemy import create_engine
from sqlalchemy.engine import make_url
from sqlalchemy.schema import CreateSchema, DropSchema

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from niduvia.config import Settings
from niduvia.main import create_app

ORIGIN = "http://testserver"


@pytest.fixture
def app(tmp_path):
    # Only this explicit variable opts into PostgreSQL. Never reuse the runtime
    # NIDUVIA_DATABASE_URL, which could point to a real application's database.
    postgres = os.getenv("NIDUVIA_TEST_POSTGRES_URL")
    database_url = "sqlite:///:memory:"
    admin_engine = None
    schema = None
    if postgres:
        url = make_url(postgres)
        if url.get_backend_name() != "postgresql" or url.host not in {"localhost","127.0.0.1","::1"} or not (url.database or "").startswith("niduvia_test"):
            raise RuntimeError("PostgreSQL tests require a loopback host and a dedicated database named niduvia_test...")
        # Discard connection query overrides, particularly host/service/search_path.
        url = url.set(drivername="postgresql+psycopg",query={})
        admin_engine = create_engine(url)
        schema = "niduvia_test_"+uuid.uuid4().hex
        with admin_engine.begin() as conn:
            conn.execute(CreateSchema(schema))
        database_url = url.update_query_dict({"options":"-csearch_path="+schema}).render_as_string(hide_password=False)
    application = create_app(Settings(environment="test",database_url=database_url,
        public_url=ORIGIN+"/niduvia",allow_registration=True,auto_migrate=True,
        web_dir=tmp_path/"web",downloads_dir=tmp_path/"downloads"))
    try:
        yield application
    finally:
        application.state.engine.dispose()
        if admin_engine is not None:
            with admin_engine.begin() as conn:
                conn.execute(DropSchema(schema,cascade=True))
            admin_engine.dispose()


@pytest.fixture
def client(app):
    with TestClient(app,headers={"Origin":ORIGIN}) as client:
        yield client


def register(client,email="parent@example.com"):
    result = client.post("/niduvia/api/auth/register",json={"name":"Parent","email":email,
        "password":"correct horse battery staple","family_name":"Family"})
    assert result.status_code == 201,result.text
    return result.json()


def child_and_device(client,platform="android"):
    register(client)
    child = client.post("/niduvia/api/children",json={"name":"Ana","age":10}).json()
    code = client.post(f"/niduvia/api/children/{child['id']}/pairing-code",json={"platform":platform}).json()["code"]
    enrolled = client.post("/niduvia/api/devices/enroll",json={"code":code,"platform":platform,
        "name":"Family device","agent_version":"1.0.0"})
    assert enrolled.status_code==201,enrolled.text
    return child,enrolled.json(),{"Authorization":"Bearer "+enrolled.json()["device_token"]}
