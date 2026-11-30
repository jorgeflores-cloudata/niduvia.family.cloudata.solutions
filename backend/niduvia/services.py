from datetime import datetime, timedelta, timezone
import math
import time
from zoneinfo import ZoneInfo
from sqlalchemy import case, func, select
from .models import Alert, Child, Device, Event, Policy, TimeRequest, Geofence, GeofenceState
from .schemas import PolicyInput

# Small, reviewable starter lists. Not a commercial URL categorization database.
CATEGORIES = [
    {"id":"adult","name":"Contenido adulto","description":"Lista inicial de dominios conocidos; no clasifica toda la web."},
    {"id":"gambling","name":"Apuestas","description":"Lista inicial de servicios de apuestas."},
    {"id":"social","name":"Redes sociales","description":"Dominios de redes sociales populares."},
    {"id":"gaming","name":"Juegos","description":"Dominios de plataformas de juegos populares."},
    {"id":"video","name":"Video y streaming","description":"Dominios de servicios de video populares."},
]
CATEGORY_DOMAINS = {
    "adult": ["pornhub.com", "xvideos.com", "xnxx.com", "redtube.com", "youporn.com", "xhamster.com"],
    "gambling": ["bet365.com", "betsson.com", "betano.com", "inkabet.pe", "apuestatotal.com", "1xbet.com"],
    "social": ["facebook.com", "instagram.com", "tiktok.com", "twitter.com", "x.com", "snapchat.com", "reddit.com"],
    "gaming": ["roblox.com", "store.steampowered.com", "epicgames.com", "twitch.tv"],
    "video": ["youtube.com", "netflix.com", "disneyplus.com", "primevideo.com"],
}


def iso(value):
    return datetime.fromtimestamp(value, timezone.utc).isoformat().replace("+00:00", "Z") if value is not None else None


def default_policy():
    return PolicyInput().model_dump(exclude={"version"})


def policy_dict(row: Policy):
    data = dict(row.data)
    domains = set(data.get("blocked_domains", []))
    for category in data.get("blocked_categories", []):
        domains.update(CATEGORY_DOMAINS.get(category, []))
    allow = data.get("allowed_domains", [])
    domains = {domain for domain in domains if not any(domain == a or domain.endswith("." + a) for a in allow)}
    return {**data, "id":row.child_id,"child_id":row.child_id,"version":row.version,
            "effective_blocked_domains":sorted(domains),"category_filter_mode":"starter_domain_list"}


def day_bounds(policy, now=None):
    local = datetime.fromtimestamp(time.time() if now is None else now, ZoneInfo(policy.data.get("timezone", "America/Lima")))
    start = local.replace(hour=0, minute=0, second=0, microsecond=0)
    return start.timestamp(), (start + timedelta(days=1)).timestamp()


def usage_by_app(db, child_id, start, end):
    """Usage timestamps end an interval; split intervals across local midnights.

    Floor once to whole seconds so adjacent daily totals conserve the integer
    duration reported by agents, including during daylight-saving transitions.
    """
    finished = func.floor(Event.occurred_at)
    began = finished - Event.duration_seconds
    clipped_finish = case((finished > end, end), else_=finished)
    clipped_start = case((began < start, start), else_=began)
    overlap = case((clipped_finish > clipped_start, clipped_finish-clipped_start), else_=0)
    rows = db.execute(select(Event.app_name,func.sum(overlap)).where(
        Event.child_id==child_id,Event.type=="usage",Event.occurred_at>=start,
        Event.occurred_at<end+300,began<end
    ).group_by(Event.app_name)).all()
    return {name:int(seconds) for name,seconds in rows if name and seconds}


def usage_budget(db, child_id, policy, now=None):
    now = time.time() if now is None else now
    start, end = day_bounds(policy, now)
    app_usage = usage_by_app(db,child_id,start,end)
    # This is cumulative use across devices, so concurrent use and DST days can
    # legitimately exceed 24 hours. Clamping would hide use and defeat bonuses.
    total = sum(app_usage.values())
    grant_rows = db.execute(select(TimeRequest.approved_minutes,TimeRequest.bonus_expires_at).where(
        TimeRequest.child_id == child_id, TimeRequest.status == "approved", TimeRequest.bonus_expires_at > now
    ).order_by(TimeRequest.bonus_expires_at)).all()
    bonus = sum(int(minutes) for minutes,_ in grant_rows)
    bonus_grants = [{"minutes":int(minutes),"expires_at":iso(expiry)} for minutes,expiry in grant_rows]
    remaining = max(0, (policy.data["daily_limit_minutes"] + bonus) * 60 - total)
    local = datetime.fromtimestamp(now, ZoneInfo(policy.data["timezone"]))
    hm = local.strftime("%H:%M")
    begin, finish = policy.data["bedtime_start"], policy.data["bedtime_end"]
    bedtime = (begin <= hm < finish if begin < finish else hm >= begin or hm < finish) if begin != finish else False
    reason = "paused" if policy.data["paused"] else "bedtime" if bedtime else "daily_limit" if remaining == 0 else None
    return {"usage_today_seconds":total,"bonus_minutes":bonus,"bonus_grants":bonus_grants,"remaining_seconds":remaining,
            "app_usage_today":app_usage,"app_usage_today_seconds":app_usage,"in_bedtime":bedtime,"blocking_reason":reason}


def child_dict(db, child):
    policy = db.get(Policy, child.id)
    return {"id":child.id,"name":child.name,"age":child.age,"avatar_color":child.avatar_color,
            "policy":policy_dict(policy), **usage_budget(db,child.id,policy)}


def device_dict(db, device):
    row = db.get(Policy,device.child_id)
    location = None
    if row.data.get("location_enabled") and device.permissions.get("location"):
        event = db.scalar(select(Event).where(Event.device_id==device.id,Event.type=="location").order_by(Event.occurred_at.desc()).limit(1))
        if event:
            location = {"latitude":event.latitude,"longitude":event.longitude,"occurred_at":iso(event.occurred_at)}
            accuracy = (event.payload or {}).get("accuracy_meters")
            if type(accuracy) in {int,float} and math.isfinite(accuracy) and accuracy>=0:
                location["accuracy_meters"] = accuracy
    return {"id":device.id,"child_id":device.child_id,"platform":device.platform,"name":device.name,
            "last_seen":iso(device.last_seen),"online":not device.revoked and time.time()-device.last_seen<180,
            "agent_version":device.agent_version,"battery_level":device.battery_level,
            "permissions":device.permissions,"applications":device.applications,"applied_policy_version":device.applied_policy_version,
            "policy_version":row.version,"revoked":device.revoked,"status":device.status,
            "policy_pending":device.applied_policy_version != row.version,"last_location":location}


def request_dict(row):
    return {"id":row.id,"child_id":row.child_id,"device_id":row.device_id,"type":"extra_time",
            "minutes":row.minutes,"reason":row.reason,"status":row.status,"approved_minutes":row.approved_minutes,
            "created_at":iso(row.created_at),"resolved_at":iso(row.resolved_at),"expires_at":iso(row.bonus_expires_at)}


def alert_dict(row):
    return {"id":row.id,"child_id":row.child_id,"device_id":row.device_id,"type":row.type,
            "message":row.message,"created_at":iso(row.created_at),"read":row.read}


def fence_dict(row):
    return {"id":row.id,"child_id":row.child_id,"name":row.name,"latitude":row.latitude,
            "longitude":row.longitude,"radius_meters":row.radius_meters}


def add_alert(db, device, kind, message, throttle=60):
    existing = db.scalar(select(Alert.id).where(Alert.device_id==device.id,Alert.type==kind,Alert.created_at>time.time()-throttle).limit(1))
    if not existing:
        db.add(Alert(family_id=device.family_id,child_id=device.child_id,device_id=device.id,type=kind,message=message[:400]))


def location_event(db, device, event):
    child = db.get(Child, device.child_id)
    accuracy = (event.payload or {}).get("accuracy_meters")
    if accuracy is None:
        accuracy = 0
    elif type(accuracy) not in {int,float} or not math.isfinite(accuracy) or accuracy<0:
        # Compatibility for previously stored data or older clients. Unknown
        # malformed precision must not crash a batch or create a false crossing.
        return
    for fence in db.scalars(select(Geofence).where(Geofence.child_id == device.child_id)):
        lat1,lat2 = math.radians(fence.latitude),math.radians(event.latitude)
        dlat,dlon = lat2-lat1,math.radians(event.longitude-fence.longitude)
        a = math.sin(dlat/2)**2+math.cos(lat1)*math.cos(lat2)*math.sin(dlon/2)**2
        distance = 6371000*2*math.asin(min(1,math.sqrt(a)))
        # A location whose uncertainty crosses the boundary cannot establish a
        # reliable enter/exit transition. Keep the last reliable state.
        if accuracy > 0 and abs(distance-fence.radius_meters) <= accuracy:
            continue
        inside = distance <= fence.radius_meters
        old = db.get(GeofenceState,(fence.id,device.id))
        if old and event.occurred_at <= old.observed_at:
            continue
        # An initial location establishes the baseline; only a transition alerts.
        if old is not None and old.inside != inside:
            action = "entró en" if inside else "salió de"
            message = f"{child.name} {action} {fence.name}."
            if time.time()-event.occurred_at>300:
                message += f" Reporte pendiente del {iso(event.occurred_at)}."
            # Independent zones/transitions must not suppress each other.
            add_alert(db,device,"geofence",message,throttle=0)
        if old is None:
            db.add(GeofenceState(fence_id=fence.id,device_id=device.id,inside=inside,observed_at=event.occurred_at))
        else:
            old.inside,old.observed_at = inside,event.occurred_at
