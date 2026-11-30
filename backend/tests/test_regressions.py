"""Ordinary functional and input-boundary regressions against synthetic families."""
from datetime import datetime, timedelta, timezone
import json
from zoneinfo import ZoneInfo
import pytest
from conftest import child_and_device, register
from niduvia.config import Settings
from niduvia.models import Alert, Child, Device, Event, Policy, TimeRequest
from niduvia.services import day_bounds, location_event, usage_budget
from sqlalchemy import func, select
from test_api import event

API = "/niduvia/api"


def test_password_spaces_are_preserved(client):
    password = "  family password with spaces  "
    result = client.post(API+"/auth/register",json={"name":" Parent ","email":"space@example.com",
        "password":password,"family_name":" Family "})
    assert result.status_code==201
    assert result.json()["user"]["name"]=="Parent"
    client.post(API+"/auth/logout")
    assert client.post(API+"/auth/login",json={"email":"space@example.com","password":password}).status_code==200
    client.post(API+"/auth/logout")
    assert client.post(API+"/auth/login",json={"email":"space@example.com","password":password.strip()}).status_code==401


def test_logout_revokes_stale_session_server_side(client):
    register(client)
    stale = client.cookies.get("niduvia_session")
    assert client.post(API+"/auth/logout").status_code==200
    assert client.get(API+"/auth/me",headers={"Cookie":"niduvia_session="+stale}).status_code==401


def test_pairing_codes_are_independent_per_platform(client):
    register(client)
    child=client.post(API+"/children",json={"name":"Ana","age":10}).json()
    codes = {platform: client.post(API+f"/children/{child['id']}/pairing-code",json={"platform":platform}).json()["code"]
             for platform in ("android","windows")}
    for platform,code in codes.items():
        result=client.post(API+"/devices/enroll",json={"platform":platform,"code":code,"name":"Synthetic device","agent_version":"1.0.0"})
        assert result.status_code==201,result.text


@pytest.mark.parametrize("domain",["bad-.example","-bad.example","a"*64+".example","127.0.0.1"])
def test_domains_must_be_supported_by_device_filters(client,domain):
    child,_,_=child_and_device(client)
    policy=child["policy"]
    policy["blocked_domains"]=[domain]
    assert client.put(API+f"/children/{child['id']}/policy",json=policy).status_code==422


def test_international_domain_is_normalized(client):
    child,_,_=child_and_device(client)
    policy=child["policy"]
    policy["blocked_domains"]=["https://tést.example/path"]
    response=client.put(API+f"/children/{child['id']}/policy",json=policy)
    assert response.status_code==200
    assert response.json()["blocked_domains"]==["xn--tst-bma.example"]


@pytest.mark.parametrize("environment,url",[("prodution","https://family.example/niduvia"),
    ("test","https:///niduvia"),("test","https://user:password@family.example/niduvia"),
    ("test","https://family.example:invalid/niduvia")])
def test_configuration_rejects_ambiguous_environment_or_origin(environment,url):
    with pytest.raises(RuntimeError):
        Settings(environment=environment,database_url="sqlite:///:memory:",public_url=url).validate()


def test_usage_interval_is_split_at_local_midnight(client,app):
    child,device,_=child_and_device(client)
    zone=ZoneInfo("America/Lima")
    midnight=datetime.now(zone).replace(hour=0,minute=0,second=0,microsecond=0)
    end=midnight.timestamp()+2.75
    with app.state.session_factory() as db:
        db.add(Event(event_id="midnight-normal-sample",device_id=device["device_id"],child_id=child["id"],
            family_id=db.get(Child,child["id"]).family_id,
            type="usage",occurred_at=end,app_name="example.exe",duration_seconds=5,payload={}))
        db.commit()
        policy=db.get(Policy,child["id"])
        today=usage_budget(db,child["id"],policy,now=midnight.timestamp()+3600)
        yesterday=usage_budget(db,child["id"],policy,now=midnight.timestamp()-3600)
        assert today["usage_today_seconds"]==2
        assert yesterday["usage_today_seconds"]==3


def test_day_bounds_preserve_dst_25_hour_day():
    policy=Policy(child_id="synthetic",data={"timezone":"America/New_York"})
    now=datetime(2026,11,1,12,tzinfo=ZoneInfo("America/New_York")).timestamp()
    start,end=day_bounds(policy,now)
    assert end-start==25*3600


def test_cumulative_usage_across_devices_is_not_clamped_to_24_hours(client,app):
    child,device,_=child_and_device(client)
    midnight=datetime.now(ZoneInfo("America/Lima")).replace(hour=0,minute=0,second=0,microsecond=0).timestamp()
    with app.state.session_factory() as db:
        family_id=db.get(Child,child["id"]).family_id
        second=Device(family_id=family_id,child_id=child["id"],platform="windows",name="Second synthetic device",
            token_hash="synthetic-unused-token",agent_version="1.0.0")
        db.add(second)
        db.flush()
        for device_id in (device["device_id"],second.id):
            for index in range(180):
                db.add(Event(event_id=f"sample-{index}",device_id=device_id,child_id=child["id"],family_id=family_id,
                    type="usage",occurred_at=midnight+5*3600+(index+1)*300,app_name="example.exe",duration_seconds=300,payload={}))
        db.commit()
        budget=usage_budget(db,child["id"],db.get(Policy,child["id"]),now=midnight+21*3600)
        assert budget["usage_today_seconds"]==30*3600
        assert budget["remaining_seconds"]==0


def test_bonus_expires_at_exact_deadline(client,app):
    child,device,_=child_and_device(client)
    now=datetime.now(timezone.utc).timestamp()
    with app.state.session_factory() as db:
        db.add(TimeRequest(family_id=db.get(Child,child["id"]).family_id,child_id=child["id"],device_id=device["device_id"],
            minutes=15,reason="Finish work",status="approved",approved_minutes=15,bonus_expires_at=now+60))
        db.commit()
        policy=db.get(Policy,child["id"])
        assert usage_budget(db,child["id"],policy,now=now+59)["bonus_minutes"]==15
        assert usage_budget(db,child["id"],policy,now=now+60)["bonus_minutes"]==0


def test_bonus_grants_keep_absolute_expiry_when_timezone_changes(client,app):
    child,device,headers=child_and_device(client)
    now=int(datetime.now(timezone.utc).timestamp())
    with app.state.session_factory() as db:
        family_id=db.get(Child,child["id"]).family_id
        for minutes,expiry in ((10,now+60),(20,now+120)):
            db.add(TimeRequest(family_id=family_id,child_id=child["id"],device_id=device["device_id"],minutes=minutes,
                reason="Time grant",status="approved",approved_minutes=minutes,bonus_expires_at=expiry))
        db.commit()
    changed=child["policy"]
    changed["timezone"]="Asia/Tokyo"
    assert client.put(API+f"/children/{child['id']}/policy",json=changed).status_code==200
    current=client.get(API+"/agent/policy",headers=headers).json()
    assert current["bonus_minutes"]==30
    assert [g["minutes"] for g in current["bonus_grants"]]==[10,20]
    assert [datetime.fromisoformat(g["expires_at"].replace("Z","+00:00")).timestamp() for g in current["bonus_grants"]]==[now+60,now+120]
    with app.state.session_factory() as db:
        policy=db.get(Policy,child["id"])
        later=usage_budget(db,child["id"],policy,now=now+60)
        assert later["bonus_minutes"]==20
        assert [g["minutes"] for g in later["bonus_grants"]]==[20]
        assert usage_budget(db,child["id"],policy,now=now+120)["bonus_grants"]==[]


def enable_location(client,child,headers):
    policy=child["policy"]
    policy["location_enabled"]=True
    client.put(API+f"/children/{child['id']}/policy",json=policy)
    client.post(API+"/agent/heartbeat",json={"agent_version":"1.0.0","permissions":{"location":True}},headers=headers)


def test_multiple_geofence_transitions_are_not_suppressed(client):
    child,_,headers=child_and_device(client)
    enable_location(client,child,headers)
    for name,lat in (("Home",-12.1),("School",-12.1005)):
        assert client.post(API+"/geofences",json={"child_id":child["id"],"name":name,"latitude":lat,"longitude":-77.1,"radius_meters":200}).status_code==201
    when=datetime.now(timezone.utc)
    inside=event("location",latitude=-12.1,longitude=-77.1,duration_seconds=0,occurred_at=when.isoformat())
    outside=event("location",latitude=-12.2,longitude=-77.2,duration_seconds=0,occurred_at=(when+timedelta(seconds=1)).isoformat())
    response=client.post(API+"/agent/events",json={"events":[outside,inside]},headers=headers)
    assert response.status_code==200
    assert len([a for a in client.get(API+"/alerts").json() if a["type"]=="geofence"])==2


def test_uncertain_location_does_not_create_false_exit(client):
    child,_,headers=child_and_device(client)
    enable_location(client,child,headers)
    client.post(API+"/geofences",json={"child_id":child["id"],"name":"Home","latitude":-12.1,"longitude":-77.1,"radius_meters":200})
    when=datetime.now(timezone.utc)
    points=[event("location",latitude=-12.1,longitude=-77.1,duration_seconds=0,occurred_at=when.isoformat(),payload={"accuracy_meters":10}),
            event("location",latitude=-12.102,longitude=-77.1,duration_seconds=0,occurred_at=(when+timedelta(seconds=1)).isoformat(),payload={"accuracy_meters":500})]
    client.post(API+"/agent/events",json={"events":points},headers=headers)
    assert client.get(API+"/alerts").json()==[]


def test_null_location_accuracy_is_treated_as_absent(client):
    child,_,headers=child_and_device(client)
    enable_location(client,child,headers)
    client.post(API+"/geofences",json={"child_id":child["id"],"name":"Home","latitude":-12.1,"longitude":-77.1,"radius_meters":200})
    when=datetime.now(timezone.utc)
    points=[event("location",latitude=-12.1,longitude=-77.1,duration_seconds=0,occurred_at=when.isoformat(),payload={"accuracy_meters":None}),
            event("location",latitude=-12.2,longitude=-77.2,duration_seconds=0,occurred_at=(when+timedelta(seconds=1)).isoformat(),payload={"accuracy_meters":None})]
    response=client.post(API+"/agent/events",json={"events":points},headers=headers)
    assert response.status_code==200,response.text
    assert response.json()["accepted"]==2
    assert len(client.get(API+"/alerts").json())==1


@pytest.mark.parametrize("accuracy",["unknown",-1,float("nan")])
def test_legacy_invalid_accuracy_is_ignored_without_false_transition(client,app,accuracy):
    child,device,headers=child_and_device(client)
    enable_location(client,child,headers)
    client.post(API+"/geofences",json={"child_id":child["id"],"name":"Home","latitude":-12.1,"longitude":-77.1,"radius_meters":200})
    with app.state.session_factory() as db:
        old=Event(type="location",occurred_at=datetime.now(timezone.utc).timestamp(),latitude=-12.2,longitude=-77.2,payload={"accuracy_meters":accuracy})
        location_event(db,db.get(Device,device["device_id"]),old)
        assert db.scalar(select(func.count()).select_from(Alert))==0


@pytest.mark.parametrize("payload",[{"accuracy_meters":"unknown"},{"granted":"yes"},{"reason":{"text":"x"}}])
def test_event_metadata_has_consistent_types(client,payload):
    _,_,headers=child_and_device(client)
    assert client.post(API+"/agent/events",json={"events":[event(payload=payload)]},headers=headers).status_code==422


@pytest.mark.parametrize("manifest",[{"artifacts":{}},{"artifacts":[None,1,{"filename":42}]}])
def test_invalid_download_manifest_is_empty_not_server_error(client,app,manifest):
    register(client)
    directory=app.state.settings.downloads_dir
    directory.mkdir()
    (directory/"manifest.json").write_text(json.dumps(manifest))
    assert client.get(API+"/downloads").json()["artifacts"]==[]
