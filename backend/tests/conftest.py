from pathlib import Path
import sys
import pytest
from fastapi.testclient import TestClient

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from niduvia.config import Settings
from niduvia.main import create_app

ORIGIN = "http://testserver"


@pytest.fixture
def app(tmp_path):
    return create_app(Settings(environment="test",database_url="sqlite:///:memory:",
        public_url=ORIGIN+"/niduvia",allow_registration=True,auto_migrate=True,
        web_dir=tmp_path/"web",downloads_dir=tmp_path/"downloads"))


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
