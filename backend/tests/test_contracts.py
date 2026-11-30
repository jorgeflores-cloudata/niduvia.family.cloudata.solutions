"""Public API smoke tests and normal concurrent-operation consistency checks."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import time
from fastapi.testclient import TestClient
import pytest
from sqlalchemy import select
from conftest import ORIGIN, child_and_device, register
from niduvia.models import Session, SetupToken
from niduvia.security import new_token, token_hash
from test_api import event

API="/niduvia/api"


def test_all_parent_collections_require_session(client):
    for path in ("/dashboard","/devices","/children","/alerts","/geofences","/requests","/reports","/downloads","/auth/me"):
        assert client.get(API+path).status_code==401,path
    config=client.get(API+"/config").json()
    assert config["version"]=="1.0.4"
    assert config.keys()=={"version","signup_enabled","setup_required","categories","base_path"}
    assert client.get("/healthz").json()=={"status":"ok","version":"1.0.4"}


def test_dashboard_request_deny_and_alert_read(client):
    child,device,headers=child_and_device(client)
    asked=client.post(API+"/agent/requests",json={"minutes":15,"reason":"Tarea"},headers=headers).json()
    denied=client.post(API+f"/requests/{asked['id']}/deny")
    assert denied.status_code==200 and denied.json()["status"]=="denied"
    dashboard=client.get(API+"/dashboard").json()
    assert dashboard["family"]["name"]=="Family"
    assert dashboard["children"][0]["id"]==child["id"]
    assert dashboard["devices"][0]["id"]==device["device_id"]
    alert=dashboard["alerts"][0]
    assert client.post(API+f"/alerts/{alert['id']}/read").status_code==200
    assert client.get(API+"/alerts").json()[0]["read"] is True
    assert client.get(API+"/agent/policy",headers=headers).json()["bonus_minutes"]==0


def test_geofence_collection_create_delete(client):
    child,_,_=child_and_device(client)
    result=client.post(API+"/geofences",json={"child_id":child["id"],"name":"School",
        "latitude":-12.1,"longitude":-77.1,"radius_meters":200})
    assert result.status_code==201
    identifier=result.json()["id"]
    assert len(client.get(API+"/geofences").json())==1
    assert client.delete(API+f"/geofences/{identifier}").status_code==200
    assert client.get(API+"/geofences").json()==[]


def test_session_expiry_is_enforced_by_server(client,app):
    register(client)
    with app.state.session_factory() as db:
        session=db.scalar(select(Session))
        session.expires_at=time.time()-1
        db.commit()
    assert client.get(API+"/dashboard").status_code==401


def test_expired_setup_does_not_create_family(client,app):
    app.state.settings.allow_registration=False
    token=new_token()
    with app.state.session_factory() as db:
        db.add(SetupToken(token_hash=token_hash(token),expires_at=time.time()-1))
        db.commit()
    response=client.post(API+"/auth/setup",json={"token":token,"name":"Owner","email":"owner@example.com",
        "password":"long owner password","family_name":"Family"})
    assert response.status_code==403
    assert client.get(API+"/config").json()["setup_required"] is True


def test_wrong_platform_does_not_consume_code(client):
    register(client)
    child=client.post(API+"/children",json={"name":"Ana","age":10}).json()
    code=client.post(API+f"/children/{child['id']}/pairing-code",json={"platform":"android"}).json()["code"]
    body={"code":code,"platform":"windows","name":"Device","agent_version":"1.0.0"}
    assert client.post(API+"/devices/enroll",json=body).status_code==403
    body["platform"]="android"
    assert client.post(API+"/devices/enroll",json=body).status_code==201


def test_revoked_device_cannot_post_any_agent_data(client):
    _,device,headers=child_and_device(client)
    client.post(API+f"/devices/{device['device_id']}/revoke")
    for path,body in (("/agent/events",{"events":[event()]}),
                      ("/agent/heartbeat",{"agent_version":"1.0.0"}),
                      ("/agent/requests",{"minutes":15})):
        assert client.post(API+path,json=body,headers=headers).status_code==401


def postgres_only(app):
    if app.state.engine.dialect.name!="postgresql":
        pytest.skip("Requires explicitly configured disposable loopback PostgreSQL")


def concurrent_posts(app,path,body,cookies=None,headers=None):
    def post():
        with TestClient(app,headers={"Origin":ORIGIN,**(headers or {})},cookies=cookies) as caller:
            response=caller.post(API+path,json=body)
            return response.status_code,response.json()
    with ThreadPoolExecutor(max_workers=2) as pool:
        return list(pool.map(lambda _:post(),range(2)))


def test_postgres_repeated_pair_click_consumes_code_once(client,app):
    postgres_only(app)
    register(client)
    child=client.post(API+"/children",json={"name":"Ana","age":10}).json()
    code=client.post(API+f"/children/{child['id']}/pairing-code",json={"platform":"android"}).json()["code"]
    results=concurrent_posts(app,"/devices/enroll",{"code":code,"platform":"android","name":"Phone","agent_version":"1.0.0"})
    assert sorted(code for code,_ in results)==[201,403]


def test_postgres_repeated_time_approval_grants_once(client,app):
    postgres_only(app)
    _,_,headers=child_and_device(client)
    asked=client.post(API+"/agent/requests",json={"minutes":15},headers=headers).json()
    results=concurrent_posts(app,f"/requests/{asked['id']}/approve",{"minutes":15},cookies=dict(client.cookies))
    assert sorted(code for code,_ in results)==[200,409]
    assert client.get(API+"/agent/policy",headers=headers).json()["bonus_minutes"]==15


def test_postgres_retried_usage_batch_is_idempotent(client,app):
    postgres_only(app)
    _,_,headers=child_and_device(client)
    results=concurrent_posts(app,"/agent/events",{"events":[event()]},headers=headers)
    assert [code for code,_ in results]==[200,200]
    assert sum(result["accepted"] for _,result in results)==1
    assert sum(result["duplicates"] for _,result in results)==1
    assert client.get(API+"/agent/policy",headers=headers).json()["usage_today_seconds"]==30
