from datetime import datetime, timedelta, timezone
import hashlib
import json
import time
import uuid
import pytest
from fastapi.testclient import TestClient
from sqlalchemy import select
from conftest import ORIGIN, register, child_and_device
from niduvia.models import PairingCode, SetupToken, User
from niduvia.security import new_token, token_hash
from niduvia import security

API = "/niduvia/api"


def event(kind="usage",**overrides):
    return {"event_id":str(uuid.uuid4()),"type":kind,"occurred_at":datetime.now(timezone.utc).isoformat(),
        "app_name":"com.example.game","duration_seconds":30,**overrides}


def test_login_logout_cookie_and_csrf(client):
    register(client)
    cookie = client.cookies.get("niduvia_session")
    assert cookie and "correct" not in cookie
    assert client.get(API+"/auth/me").status_code==200
    assert client.post(API+"/children",json={"name":"A","age":5},headers={"Origin":"https://evil.example"}).status_code==403
    assert client.post(API+"/auth/logout").status_code==200
    assert client.get(API+"/auth/me").status_code==401
    assert client.post(API+"/auth/login",json={"email":"parent@example.com","password":"wrong"}).status_code==401
    assert client.post(API+"/auth/login",json={"email":"parent@example.com","password":"correct horse battery staple"}).status_code==200


def test_password_hash_is_not_plaintext(client,app):
    register(client)
    with app.state.session_factory() as db:
        user = db.scalar(select(User))
        assert user.password_hash.startswith("scrypt$")
        assert "correct horse" not in user.password_hash


def test_auth_capacity_returns_retry_without_waiting(client):
    register(client)
    security._HASH_SLOTS.acquire()
    try:
        response=client.post(API+"/auth/login",json={"email":"parent@example.com","password":"correct horse battery staple"})
        assert response.status_code==429
        assert response.headers["retry-after"]=="2"
    finally:
        security._HASH_SLOTS.release()


def test_chunked_body_is_bounded_before_json_parse(client):
    def chunks():
        for _ in range(9):
            yield b"x"*65536
    response=client.post(API+"/auth/login",content=chunks(),headers={"Content-Type":"application/json"})
    assert response.status_code==413


def test_family_isolation_including_mutations(client,app):
    child,device,headers = child_and_device(client)
    with TestClient(app,headers={"Origin":ORIGIN}) as other:
        register(other,"second@example.com")
        assert other.get(API+"/children").json()==[]
        assert other.get(API+f"/children/{child['id']}/policy").status_code==404
        assert other.put(API+f"/children/{child['id']}/policy",json=child["policy"]).status_code==404
        assert other.post(API+f"/devices/{device['device_id']}/revoke").status_code==404
        assert other.post(API+"/geofences",json={"child_id":child["id"],"name":"Home","latitude":-12,"longitude":-77,"radius_meters":150}).status_code==404


def test_pairing_code_single_use_and_revocation(client):
    register(client)
    child = client.post(API+"/children",json={"name":"Ana","age":10}).json()
    code = client.post(API+f"/children/{child['id']}/pairing-code",json={"platform":"windows"}).json()["code"]
    body={"code":code,"platform":"windows","name":"PC","agent_version":"1.0.0","user_sid":"S-1-5-21-1"}
    result = client.post(API+"/devices/enroll",json=body)
    assert result.status_code==201
    assert client.post(API+"/devices/enroll",json=body).status_code==403
    headers={"Authorization":"Bearer "+result.json()["device_token"]}
    assert client.get(API+"/agent/policy",headers=headers).status_code==200
    client.post(API+f"/devices/{result.json()['device_id']}/revoke")
    assert client.get(API+"/agent/policy",headers=headers).status_code==401


def test_expired_pairing_code(client,app):
    register(client)
    child=client.post(API+"/children",json={"name":"Ana","age":10}).json()
    code=client.post(API+f"/children/{child['id']}/pairing-code",json={"platform":"android"}).json()["code"]
    with app.state.session_factory() as db:
        pairing=db.scalar(select(PairingCode))
        pairing.expires_at=time.time()-1
        db.commit()
    assert client.post(API+"/devices/enroll",json={"code":code,"platform":"android","name":"phone","agent_version":"1.0.0"}).status_code==403


def test_events_idempotent_and_usage_budget(client):
    child,device,headers=child_and_device(client)
    sample=event()
    first=client.post(API+"/agent/events",json={"events":[sample]},headers=headers)
    assert first.json()=={"accepted":1,"duplicates":0,"rejected":[]}
    assert client.post(API+"/agent/events",json={"events":[sample]},headers=headers).json()["duplicates"]==1
    policy=client.get(API+"/agent/policy",headers=headers).json()
    assert policy["usage_today_seconds"]==30
    assert policy["remaining_seconds"]==120*60-30
    assert policy["app_usage_today"]["com.example.game"]==30
    report=client.get(API+"/reports").json()
    assert report["top_apps"][0]["duration_seconds"]==30


@pytest.mark.parametrize("overrides",[
    {"duration_seconds":301},
    {"duration_seconds":-1},
    {"occurred_at":datetime.now().isoformat()},
    {"payload":{"chat_text":"private content"}},
])
def test_bad_event_rejected(client,overrides):
    _,_,headers=child_and_device(client)
    assert client.post(API+"/agent/events",json={"events":[event(**overrides)]},headers=headers).status_code==422


def test_null_optional_event_fields_from_windows(client):
    _,_,headers=child_and_device(client)
    usage=event(payload=None)
    blocked=event("blocked_app",duration_seconds=None,payload=None)
    response=client.post(API+"/agent/events",json={"events":[usage,blocked]},headers=headers)
    assert response.status_code==200,response.text
    assert response.json()["accepted"]==2


def test_old_or_future_events_cannot_poison_queue(client):
    _,_,headers=child_and_device(client)
    old=event(occurred_at=(datetime.now(timezone.utc)-timedelta(days=32)).isoformat())
    future=event(occurred_at=(datetime.now(timezone.utc)+timedelta(hours=1)).isoformat())
    valid=event()
    response=client.post(API+"/agent/events",json={"events":[old,future,valid]},headers=headers)
    assert response.status_code==200
    assert response.json()["accepted"]==1
    assert len(response.json()["rejected"])==2
    assert client.get(API+"/agent/policy",headers=headers).json()["usage_today_seconds"]==30


def test_device_cannot_use_parent_api(app,client):
    _,_,headers=child_and_device(client)
    other=TestClient(app)
    assert other.get(API+"/children",headers=headers).status_code==401


def test_policy_version_conflict_and_normalization(client):
    child,_,_=child_and_device(client)
    policy=child["policy"]
    policy["blocked_domains"]=["https://WWW.Example.com/something","www.example.com"]
    update=client.put(API+f"/children/{child['id']}/policy",json=policy)
    assert update.status_code==200,update.text
    assert update.json()["version"]==2
    assert update.json()["blocked_domains"]==["www.example.com"]
    assert "pornhub.com" in update.json()["effective_blocked_domains"]
    assert client.put(API+f"/children/{child['id']}/policy",json=policy).status_code==409


def test_heartbeat_applied_version_and_permissions(client):
    child,_,headers=child_and_device(client)
    result=client.post(API+"/agent/heartbeat",json={"agent_version":"1.0.0","applied_policy_version":1,
        "permissions":{"location":False,"vpn":True},"applications":[{"id":"com.example.game","name":"Example game"}],"battery_level":10},headers=headers)
    assert result.status_code==200,result.text
    device=client.get(API+"/devices").json()[0]
    assert not device["policy_pending"]
    assert device["applications"][0]["id"]=="com.example.game"
    assert client.get(API+"/alerts").json()[0]["type"]=="low_battery"
    assert client.post(API+"/agent/heartbeat",json={"agent_version":"1.0.0","applied_policy_version":999},headers=headers).status_code==422


def test_extra_time_resolved_once_and_expires_today(client):
    child,_,headers=child_and_device(client)
    requested=client.post(API+"/agent/requests",json={"minutes":15,"reason":"Terminar una tarea"},headers=headers).json()
    approved=client.post(API+f"/requests/{requested['id']}/approve",json={"minutes":20})
    assert approved.status_code==200
    assert approved.json()["status"]=="approved"
    assert client.post(API+f"/requests/{requested['id']}/approve",json={"minutes":20}).status_code==409
    assert client.get(API+"/agent/policy",headers=headers).json()["bonus_minutes"]==20


def test_location_needs_policy_and_device_permission(client):
    child,_,headers=child_and_device(client)
    location=event("location",latitude=-12.1,longitude=-77.1,duration_seconds=0,app_name=None)
    result=client.post(API+"/agent/events",json={"events":[location]},headers=headers)
    assert result.json()["rejected"][0]["reason"]=="location_not_authorized"
    policy=child["policy"]
    policy["location_enabled"]=True
    client.put(API+f"/children/{child['id']}/policy",json=policy)
    client.post(API+"/agent/heartbeat",json={"agent_version":"1.0.0","permissions":{"location":True}},headers=headers)
    assert client.post(API+"/agent/events",json={"events":[location]},headers=headers).json()["accepted"]==1
    assert client.get(API+"/devices").json()[0]["last_location"]["latitude"] == -12.1
    client.post(API+"/agent/heartbeat",json={"agent_version":"1.0.0","permissions":{"location":False}},headers=headers)
    assert client.get(API+"/devices").json()[0]["last_location"] is None


def test_control_host_cannot_be_blocked_and_allowlist_wins(client):
    child,_,_=child_and_device(client)
    policy=child["policy"]
    policy["blocked_domains"]=["testserver"]
    assert client.put(API+f"/children/{child['id']}/policy",json=policy).status_code==422
    policy["blocked_domains"]=["example.com","sub.example.com"]
    policy["allowed_domains"]=["example.com"]
    response=client.put(API+f"/children/{child['id']}/policy",json=policy)
    assert response.status_code==200
    assert "example.com" not in response.json()["effective_blocked_domains"]
    assert "sub.example.com" not in response.json()["effective_blocked_domains"]


def test_geofence_transition_and_sos(client):
    child,_,headers=child_and_device(client)
    policy=child["policy"]
    policy["location_enabled"]=True
    client.put(API+f"/children/{child['id']}/policy",json=policy)
    client.post(API+"/agent/heartbeat",json={"agent_version":"1.0.0","permissions":{"location":True}},headers=headers)
    client.post(API+"/geofences",json={"child_id":child["id"],"name":"Casa","latitude":-12.1,"longitude":-77.1,"radius_meters":200})
    first=event("location",latitude=-12.1,longitude=-77.1,duration_seconds=0,app_name=None)
    second=event("location",latitude=-12.2,longitude=-77.2,duration_seconds=0,app_name=None)
    client.post(API+"/agent/events",json={"events":[first,second,event("sos",duration_seconds=0)]},headers=headers)
    types={a["type"] for a in client.get(API+"/alerts").json()}
    assert types=={"geofence","sos"}


def test_bootstrap_one_use_and_public_registration_closed(app):
    app.state.settings.allow_registration=False
    with TestClient(app,headers={"Origin":ORIGIN}) as c:
        token=new_token()
        with app.state.session_factory() as db:
            db.add(SetupToken(token_hash=token_hash(token),expires_at=time.time()+600))
            db.commit()
        assert c.get(API+"/config").json()["setup_required"]
        body={"token":token,"name":"Owner","email":"owner@example.com","password":"good password with words","family_name":"Family"}
        assert c.post(API+"/auth/setup",json=body).status_code==200
        assert not c.get(API+"/config").json()["setup_required"]
        assert c.post(API+"/auth/setup",json=body).status_code==409
        assert c.post(API+"/auth/register",json=body).status_code==403


def test_downloads_only_match_manifest_and_auth(client,app,tmp_path):
    register(client)
    directory=app.state.settings.downloads_dir
    directory.mkdir()
    (directory/"Niduvia.apk").write_bytes(b"fixture")
    entries=[{"filename":"Niduvia.apk","platform":"android","sha256":"bad"},
        {"filename":"missing.exe","platform":"windows","sha256":"bad"}]
    (directory/"manifest.json").write_text(json.dumps({"artifacts":entries}))
    assert client.get(API+"/downloads").json()["artifacts"]==[]
    entries[0]["sha256"]=hashlib.sha256(b"fixture").hexdigest()
    (directory/"manifest.json").write_text(json.dumps({"artifacts":entries}))
    artifacts=client.get(API+"/downloads").json()["artifacts"]
    assert len(artifacts)==1
    assert client.get(artifacts[0]["url"]).content==b"fixture"
    client.post(API+"/auth/logout")
    assert client.get(artifacts[0]["url"]).status_code==401


def test_download_signing_metadata_is_explicit_and_bounded(client,app):
    register(client)
    directory=app.state.settings.downloads_dir
    directory.mkdir()
    (directory/"Niduvia.apk").write_bytes(b"fixture")
    entry={"filename":"Niduvia.apk","platform":"android","sha256":hashlib.sha256(b"fixture").hexdigest(),
        "signed":True,"channel":"pilot","signing":"development-certificate",
        "label":"APK piloto firmado con certificado de desarrollo\n"+"x"*200}
    (directory/"manifest.json").write_text(json.dumps({"artifacts":[entry]}))
    artifact=client.get(API+"/downloads").json()["artifacts"][0]
    assert artifact["signed"] is True
    assert artifact["channel"]=="pilot"
    assert artifact["signing"]=="development-certificate"
    assert artifact["label"].startswith("APK piloto firmado con certificado de desarrollo")
    assert "\n" not in artifact["label"] and len(artifact["label"])==160
