"""Niduvia HTTP control plane; all parent resources are scoped to a family."""
from contextlib import asynccontextmanager
from datetime import datetime, timedelta, timezone
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import time
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo

from fastapi import APIRouter, Depends, FastAPI, HTTPException, Query, Request, Response
from fastapi.responses import FileResponse, JSONResponse, RedirectResponse
from fastapi.staticfiles import StaticFiles
from fastapi.exceptions import RequestValidationError
from sqlalchemy import delete, func, select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session as DBSession

from . import __version__
from .config import Settings
from .database import check_schema, make_engine, migrate, session_factory
from .models import Alert, Child, Device, Event, Family, Geofence, GeofenceState, PairingCode, Policy, Session, SetupToken, TimeRequest, User
from .schemas import ChildCreate, Enrollment, EventBatch, FenceInput, Heartbeat, Login, PairingInput, PolicyInput, Registration, RequestApproval, RequestInput, SetupRegistration
from .security import AuthenticationBusy, RateLimiter, RequestBodyLimit, hash_password, new_token, token_hash, verify_password
from .services import CATEGORIES, add_alert, alert_dict, child_dict, day_bounds, default_policy, device_dict, fence_dict, iso, location_event, policy_dict, request_dict, usage_budget, usage_by_app

API = "/niduvia/api"


def create_app(settings: Settings | None = None) -> FastAPI:
    settings = settings or Settings()
    settings.validate()
    engine = make_engine(settings.database_url)
    make_session = session_factory(engine)
    limiter = RateLimiter()

    @asynccontextmanager
    async def lifespan(app):
        if settings.auto_migrate:
            migrate(engine)
        else:
            check_schema(engine)
        yield
        engine.dispose()

    app = FastAPI(title="Faro de Cloudata", version=__version__, lifespan=lifespan,
                  docs_url=f"{API}/docs" if settings.environment != "production" else None,
                  redoc_url=None, openapi_url=f"{API}/openapi.json" if settings.environment != "production" else None)
    app.state.settings, app.state.engine, app.state.session_factory = settings,engine,make_session
    app.add_middleware(RequestBodyLimit,limit=524288)

    @app.exception_handler(RequestValidationError)
    async def validation_error(request, exc):
        # Do not echo password, pairing token or private request input on errors.
        errors = [{"loc":e["loc"],"msg":e["msg"],"type":e["type"]} for e in exc.errors()]
        return JSONResponse({"detail":errors},status_code=422)

    @app.exception_handler(AuthenticationBusy)
    async def authentication_busy(request, exc):
        return JSONResponse({"detail":"Estamos verificando otro acceso. Intenta de nuevo en unos segundos."},status_code=429,headers={"Retry-After":"2"})

    @app.middleware("http")
    async def security_headers(request: Request, call_next):
        if request.url.path.startswith(API) and request.method not in {"GET","HEAD","OPTIONS"}:
            try:
                body_size = int(request.headers.get("content-length", "0") or "0")
            except ValueError:
                return JSONResponse({"detail":"Tamaño de solicitud inválido"},status_code=400)
            if body_size > 524288:
                return JSONResponse({"detail":"La solicitud es demasiado grande"},status_code=413)
            origin = request.headers.get("origin")
            referer = request.headers.get("referer")
            if origin and origin != settings.origin:
                return JSONResponse({"detail":"Origen no permitido"},status_code=403)
            if request.headers.get("sec-fetch-site") == "cross-site":
                return JSONResponse({"detail":"Origen no permitido"},status_code=403)
            if settings.cookie_name in request.cookies and not origin:
                ref_origin = None
                if referer:
                    u = urlsplit(referer)
                    ref_origin = f"{u.scheme}://{u.netloc}"
                if ref_origin != settings.origin:
                    return JSONResponse({"detail":"Falta verificación del origen"},status_code=403)
        response = await call_next(request)
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["Permissions-Policy"] = "camera=(), microphone=(), geolocation=(self)"
        response.headers["Content-Security-Policy"] = "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'"
        if settings.secure_cookie:
            response.headers["Strict-Transport-Security"] = "max-age=31536000"
        if request.url.path.startswith(API):
            response.headers["Cache-Control"] = "no-store"
        return response

    def db_dependency():
        with make_session() as db:
            yield db

    def rate(request, name, limit=30, seconds=60):
        ip = request.client.host if request.client else "unknown"
        if not limiter.hit(f"{name}:{ip}",limit,seconds):
            raise HTTPException(429,"Demasiados intentos. Intenta más tarde.",headers={"Retry-After":str(seconds)})

    def parent(request: Request, db: DBSession = Depends(db_dependency)):
        token = request.cookies.get(settings.cookie_name)
        if not token:
            raise HTTPException(401,"Inicia sesión para continuar")
        session = db.get(Session, token_hash(token))
        if not session or session.expires_at <= time.time():
            raise HTTPException(401,"La sesión ha caducado")
        user = db.get(User,session.user_id)
        if not user:
            raise HTTPException(401,"Sesión inválida")
        return user

    def agent(request: Request, db: DBSession = Depends(db_dependency)):
        authorization = request.headers.get("authorization", "")
        if not authorization.startswith("Bearer ") or len(authorization)>512:
            raise HTTPException(401,"Credencial de dispositivo requerida")
        device = db.scalar(select(Device).where(Device.token_hash==token_hash(authorization[7:]),Device.revoked.is_(False)))
        if not device:
            raise HTTPException(401,"Dispositivo no autorizado o desvinculado")
        return device

    def owned(db, cls, identifier, family_id):
        row = db.get(cls,identifier)
        if row is None or row.family_id != family_id:
            raise HTTPException(404,"No encontrado")
        return row

    def auth_result(db, user):
        family = db.get(Family,user.family_id)
        return {"user":{"id":user.id,"name":user.name,"email":user.email},"family":{"id":family.id,"name":family.name}}

    def login_cookie(db, response, user):
        value = new_token()
        db.add(Session(token_hash=token_hash(value),user_id=user.id,expires_at=time.time()+settings.session_days*86400))
        # Bound retained expired session metadata.
        db.execute(delete(Session).where(Session.expires_at < time.time()))
        db.commit()
        response.set_cookie(settings.cookie_name,value,max_age=settings.session_days*86400,httponly=True,secure=settings.secure_cookie,samesite="strict",path="/niduvia")

    def create_family(db, data):
        family = Family(name=data.family_name.strip())
        db.add(family)
        db.flush()
        user = User(family_id=family.id,name=data.name.strip(),email=str(data.email).lower(),password_hash=hash_password(data.password))
        db.add(user)
        try:
            db.flush()
        except IntegrityError:
            db.rollback()
            raise HTTPException(409,"No se pudo crear la cuenta con estos datos")
        return user

    router = APIRouter(prefix=API)

    @app.get("/healthz", include_in_schema=False)
    @router.get("/health")
    def health(db: DBSession = Depends(db_dependency)):
        db.execute(select(1))
        return {"status":"ok","version":__version__}

    @router.get("/config")
    def config(db: DBSession = Depends(db_dependency)):
        return {"version":__version__,"signup_enabled":settings.allow_registration,
                "setup_required":db.scalar(select(func.count()).select_from(User)) == 0,
                "categories":CATEGORIES,"base_path":"/niduvia"}

    @router.post("/auth/setup")
    def setup(data: SetupRegistration, request: Request, response: Response, db: DBSession = Depends(db_dependency)):
        rate(request,"setup",6,900)
        # PostgreSQL advisory lock prevents two first-admin requests racing.
        if engine.dialect.name == "postgresql":
            from sqlalchemy import text
            db.execute(text("SELECT pg_advisory_xact_lock(1746380292)"))
        if db.scalar(select(func.count()).select_from(User)):
            raise HTTPException(409,"La configuración inicial ya está completada")
        now = time.time()
        digest = token_hash(data.token)
        token = db.get(SetupToken,digest)
        valid_db_token = bool(token and not token.consumed and token.expires_at > now)
        env_digest = os.getenv("NIDUVIA_SETUP_TOKEN_HASH", "")
        try:
            env_expiry = float(os.getenv("NIDUVIA_SETUP_TOKEN_EXPIRES", "0"))
        except ValueError:
            env_expiry = 0
        valid_env_token = len(env_digest)==64 and env_expiry>now and hmac.compare_digest(env_digest,digest)
        if not valid_db_token and not valid_env_token:
            raise HTTPException(403,"Enlace de configuración inválido o caducado")
        if token:
            token.consumed = True
        user = create_family(db,data)
        login_cookie(db,response,user)
        return auth_result(db,user)

    @router.post("/auth/register",status_code=201)
    def register(data: Registration, request: Request, response: Response, db: DBSession = Depends(db_dependency)):
        if not settings.allow_registration:
            raise HTTPException(403,"El registro público está cerrado")
        rate(request,"register",5,3600)
        user = create_family(db,data)
        login_cookie(db,response,user)
        return auth_result(db,user)

    @router.post("/auth/login")
    def login(data: Login, request: Request, response: Response, db: DBSession = Depends(db_dependency)):
        rate(request,"login",10,900)
        user = db.scalar(select(User).where(User.email==str(data.email).lower()))
        # Keep expensive work even for unknown accounts to avoid fast enumeration.
        dummy = "scrypt$131072$8$1$00000000000000000000000000000000$0000000000000000000000000000000000000000000000000000000000000000"
        valid = verify_password(data.password,user.password_hash if user else dummy)
        if not user or not valid:
            raise HTTPException(401,"Correo o contraseña incorrectos")
        login_cookie(db,response,user)
        return auth_result(db,user)

    @router.post("/auth/logout")
    def logout(request: Request, response: Response, user=Depends(parent), db: DBSession=Depends(db_dependency)):
        db.execute(delete(Session).where(Session.token_hash==token_hash(request.cookies[settings.cookie_name])))
        db.commit()
        response.delete_cookie(settings.cookie_name,path="/niduvia",secure=settings.secure_cookie,samesite="strict")
        return {"ok":True}

    @router.get("/auth/me")
    def me(user=Depends(parent), db: DBSession=Depends(db_dependency)):
        return auth_result(db,user)

    @router.get("/children")
    def children(user=Depends(parent),db: DBSession=Depends(db_dependency)):
        return [child_dict(db,c) for c in db.scalars(select(Child).where(Child.family_id==user.family_id).order_by(Child.created_at))]

    @router.post("/children",status_code=201)
    def new_child(data: ChildCreate,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        if db.scalar(select(func.count()).select_from(Child).where(Child.family_id==user.family_id)) >= 20:
            raise HTTPException(409,"La familia alcanzó el máximo de perfiles")
        child = Child(family_id=user.family_id,**data.model_dump())
        db.add(child)
        db.flush()
        db.add(Policy(child_id=child.id,version=1,data=default_policy()))
        db.commit()
        return child_dict(db,child)

    @router.get("/children/{identifier}/policy")
    def get_policy(identifier: str,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        owned(db,Child,identifier,user.family_id)
        return policy_dict(db.get(Policy,identifier))

    @router.put("/children/{identifier}/policy")
    def update_policy(identifier: str,data: PolicyInput,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        owned(db,Child,identifier,user.family_id)
        control_host = urlsplit(settings.public_url).hostname
        if any(control_host == d or control_host.endswith("." + d) for d in data.blocked_domains):
            raise HTTPException(422,"No puedes bloquear el servidor de administración de Faro")
        policy = db.scalar(select(Policy).where(Policy.child_id==identifier).with_for_update())
        if data.version is not None and data.version != policy.version:
            raise HTTPException(409,"La regla cambió en otra sesión. Actualiza y vuelve a intentar.")
        policy.data = data.model_dump(exclude={"version"})
        policy.version += 1
        db.commit()
        return policy_dict(policy)

    @router.post("/children/{identifier}/pairing-code")
    def pairing(identifier: str,data: PairingInput,request: Request,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        rate(request,"pairing",20,600)
        owned(db,Child,identifier,user.family_id)
        alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        raw = "".join(secrets.choice(alphabet) for _ in range(12))
        expires = time.time()+600
        db.execute(delete(PairingCode).where(PairingCode.child_id==identifier,PairingCode.platform==data.platform))
        db.add(PairingCode(code_hash=token_hash(raw),child_id=identifier,platform=data.platform,expires_at=expires))
        db.commit()
        return {"code":"-".join(raw[n:n+4] for n in range(0,12,4)),"expires_at":iso(expires),"platform":data.platform}

    @router.post("/devices/enroll",status_code=201)
    def enroll(data: Enrollment,request: Request,db: DBSession=Depends(db_dependency)):
        rate(request,"enroll",15,600)
        digest = token_hash(re.sub(r"[-\s]","",data.code).upper())
        code = db.scalar(select(PairingCode).where(PairingCode.code_hash==digest).with_for_update())
        if not code or code.consumed or code.expires_at <= time.time() or code.platform!=data.platform:
            raise HTTPException(403,"Código inválido, usado o caducado")
        child = db.get(Child,code.child_id)
        if db.scalar(select(func.count()).select_from(Device).where(Device.family_id==child.family_id,Device.revoked.is_(False))) >= 50:
            raise HTTPException(409,"Máximo de dispositivos alcanzado")
        result = db.execute(update(PairingCode).where(PairingCode.code_hash==digest,PairingCode.consumed.is_(False)).values(consumed=True))
        if result.rowcount != 1:
            raise HTTPException(403,"El código ya fue utilizado")
        value = new_token()
        device = Device(family_id=child.family_id,child_id=child.id,platform=data.platform,name=data.name,
                        token_hash=token_hash(value),user_sid=data.user_sid,agent_version=data.agent_version)
        db.add(device)
        db.commit()
        return {"device_token":value,"device_id":device.id,"child":{"id":child.id,"name":child.name},"policy":policy_dict(db.get(Policy,child.id))}

    @router.get("/devices")
    def devices(user=Depends(parent),db: DBSession=Depends(db_dependency)):
        return [device_dict(db,d) for d in db.scalars(select(Device).where(Device.family_id==user.family_id).order_by(Device.created_at))]

    @router.post("/devices/{identifier}/revoke")
    def revoke(identifier: str,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        device = owned(db,Device,identifier,user.family_id)
        device.revoked = True
        device.status = "revoked"
        db.commit()
        return {"ok":True}

    def agent_policy(db,device):
        policy = db.get(Policy,device.child_id)
        child = db.get(Child,device.child_id)
        return {"policy":policy_dict(policy),"child":{"id":child.id,"name":child.name},"server_time":iso(time.time()),**usage_budget(db,child.id,policy)}

    @router.get("/agent/policy")
    def agent_get_policy(device=Depends(agent),db: DBSession=Depends(db_dependency)):
        return agent_policy(db,device)

    @router.post("/agent/heartbeat")
    def heartbeat(data: Heartbeat,request: Request,device=Depends(agent),db: DBSession=Depends(db_dependency)):
        rate(request,"heartbeat:"+device.id,120,60)
        policy = db.get(Policy,device.child_id)
        if data.applied_policy_version > policy.version:
            raise HTTPException(422,"Versión de política desconocida")
        if data.battery_level is not None and data.battery_level <= 15 and (device.battery_level is None or device.battery_level > 15):
            add_alert(db,device,"low_battery",f"Batería baja en {device.name}: {data.battery_level}%.",3600)
        if any(device.permissions.get(k) is True and v is False for k,v in data.permissions.items()):
            add_alert(db,device,"permission_change",f"Se desactivó un permiso de protección en {device.name}.",300)
        device.last_seen = time.time()
        device.permissions = data.permissions
        device.applications = [item.model_dump() for item in data.applications]
        device.agent_version = data.agent_version
        device.status = data.status
        device.battery_level = data.battery_level
        device.applied_policy_version = data.applied_policy_version
        db.commit()
        return {"ok":True,"server_time":iso(time.time()),"policy_version":policy.version}

    @router.post("/agent/events")
    def events(data: EventBatch,request: Request,device=Depends(agent),db: DBSession=Depends(db_dependency)):
        rate(request,"events:"+device.id,120,60)
        # Serialize normal overlapping/retried batches for this device, including
        # geofence state initialization, without locking any other family's rows.
        device = db.scalar(select(Device).where(Device.id==device.id).with_for_update().execution_options(populate_existing=True))
        if device.revoked:
            raise HTTPException(401,"Dispositivo desvinculado")
        accepted,duplicates,rejected = 0,0,[]
        policy = db.get(Policy,device.child_id)
        for item in sorted(data.events, key=lambda item:item.occurred_at.timestamp()):
            if item.occurred_at.timestamp() > time.time()+300 or item.occurred_at.timestamp() < time.time()-31*86400:
                rejected.append({"event_id":item.event_id,"reason":"timestamp_out_of_range"})
                continue
            if item.type=="location" and not (policy.data["location_enabled"] and device.permissions.get("location")):
                rejected.append({"event_id":item.event_id,"reason":"location_not_authorized"})
                continue
            if item.type!="location" and (item.latitude is not None or item.longitude is not None):
                rejected.append({"event_id":item.event_id,"reason":"unexpected_location"})
                continue
            values = item.model_dump(exclude={"occurred_at"})
            values["app_name"] = item.app_name.lower() if item.app_name else None
            event = Event(**values,occurred_at=item.occurred_at.timestamp(),device_id=device.id,child_id=device.child_id,family_id=device.family_id)
            try:
                with db.begin_nested():
                    db.add(event)
                    db.flush()
            except IntegrityError:
                duplicates += 1
                continue
            accepted += 1
            if item.type=="sos":
                add_alert(db,device,"sos",f"{db.get(Child,device.child_id).name} pidió ayuda desde {device.name}.",30)
            elif item.type=="location":
                location_event(db,device,event)
            elif item.type=="permission_change":
                add_alert(db,device,"permission_change",f"Cambio de permisos informado por {device.name}.",300)
        device.last_seen = time.time()
        db.commit()
        return {"accepted":accepted,"duplicates":duplicates,"rejected":rejected}

    @router.post("/agent/requests",status_code=201)
    def agent_request(data: RequestInput,request: Request,device=Depends(agent),db: DBSession=Depends(db_dependency)):
        rate(request,"time-request:"+device.id,5,3600)
        device = db.scalar(select(Device).where(Device.id==device.id).with_for_update().execution_options(populate_existing=True))
        if device.revoked:
            raise HTTPException(401,"Dispositivo desvinculado")
        pending = db.scalar(select(TimeRequest).where(TimeRequest.device_id==device.id,TimeRequest.status=="pending"))
        if pending:
            return request_dict(pending)
        row = TimeRequest(family_id=device.family_id,child_id=device.child_id,device_id=device.id,minutes=data.minutes,reason=data.reason)
        db.add(row)
        add_alert(db,device,"time_request",f"{db.get(Child,device.child_id).name} solicita {data.minutes} minutos más.",10)
        db.commit()
        return request_dict(row)

    @router.get("/requests")
    def requests(user=Depends(parent),db: DBSession=Depends(db_dependency)):
        return [request_dict(r) for r in db.scalars(select(TimeRequest).where(TimeRequest.family_id==user.family_id).order_by(TimeRequest.created_at.desc()).limit(100))]

    @router.post("/requests/{identifier}/approve")
    def approve(identifier: str,data: RequestApproval,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        row = owned(db,TimeRequest,identifier,user.family_id)
        if row.status!="pending":
            raise HTTPException(409,"La solicitud ya fue resuelta")
        _,end = day_bounds(db.get(Policy,row.child_id))
        result = db.execute(update(TimeRequest).where(TimeRequest.id==identifier,TimeRequest.status=="pending").values(status="approved",approved_minutes=data.minutes,bonus_expires_at=end,resolved_at=time.time()))
        if result.rowcount!=1:
            raise HTTPException(409,"La solicitud ya fue resuelta")
        db.commit()
        db.refresh(row)
        return request_dict(row)

    @router.post("/requests/{identifier}/deny")
    def deny(identifier: str,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        row = owned(db,TimeRequest,identifier,user.family_id)
        result = db.execute(update(TimeRequest).where(TimeRequest.id==identifier,TimeRequest.status=="pending").values(status="denied",resolved_at=time.time()))
        if result.rowcount!=1:
            raise HTTPException(409,"La solicitud ya fue resuelta")
        db.commit()
        db.refresh(row)
        return request_dict(row)

    @router.get("/alerts")
    def alerts(user=Depends(parent),db: DBSession=Depends(db_dependency)):
        return [alert_dict(a) for a in db.scalars(select(Alert).where(Alert.family_id==user.family_id).order_by(Alert.created_at.desc()).limit(100))]

    @router.post("/alerts/{identifier}/read")
    def read_alert(identifier: str,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        row = owned(db,Alert,identifier,user.family_id)
        row.read = True
        db.commit()
        return {"ok":True}

    @router.get("/geofences")
    def fences(user=Depends(parent),db: DBSession=Depends(db_dependency)):
        return [fence_dict(f) for f in db.scalars(select(Geofence).where(Geofence.family_id==user.family_id))]

    @router.post("/geofences",status_code=201)
    def new_fence(data: FenceInput,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        owned(db,Child,data.child_id,user.family_id)
        if db.scalar(select(func.count()).select_from(Geofence).where(Geofence.family_id==user.family_id)) >= 50:
            raise HTTPException(409,"Máximo de zonas alcanzado")
        row = Geofence(family_id=user.family_id,**data.model_dump())
        db.add(row)
        db.commit()
        return fence_dict(row)

    @router.delete("/geofences/{identifier}")
    def delete_fence(identifier: str,user=Depends(parent),db: DBSession=Depends(db_dependency)):
        row = owned(db,Geofence,identifier,user.family_id)
        db.execute(delete(GeofenceState).where(GeofenceState.fence_id==identifier))
        db.delete(row)
        db.commit()
        return {"ok":True}

    @router.get("/reports")
    def reports(days: int=Query(default=7,ge=1,le=31),user=Depends(parent),db: DBSession=Depends(db_dependency)):
        children_rows = list(db.scalars(select(Child).where(Child.family_id==user.family_id)))
        daily,top_apps,blocked = [],{},[]
        for child in children_rows:
            tz = ZoneInfo(db.get(Policy,child.id).data["timezone"])
            today = datetime.now(tz).date()
            first = datetime.combine(today-timedelta(days=days-1),datetime.min.time(),tzinfo=tz).timestamp()
            final = datetime.combine(today+timedelta(days=1),datetime.min.time(),tzinfo=tz).timestamp()
            for app_name,seconds in usage_by_app(db,child.id,first,final).items():
                top_apps[(app_name,child.id)] = seconds
            for e in db.scalars(select(Event).where(Event.child_id==child.id,Event.type.in_(["blocked_app","blocked_web"]),
                Event.occurred_at>=first,Event.occurred_at<final).order_by(Event.occurred_at.desc()).limit(200)):
                blocked.append({"child_id":child.id,"device_id":e.device_id,"type":e.type,"app_name":e.app_name,"domain":e.domain,"occurred_at":iso(e.occurred_at)})
            for offset in range(days-1,-1,-1):
                date = today-timedelta(days=offset)
                start = datetime.combine(date,datetime.min.time(),tzinfo=tz).timestamp()
                end = datetime.combine(date+timedelta(days=1),datetime.min.time(),tzinfo=tz).timestamp()
                seconds = sum(usage_by_app(db,child.id,start,end).values())
                daily.append({"child_id":child.id,"date":str(date),"seconds":seconds,"duration_seconds":seconds})
        blocked.sort(key=lambda e:e["occurred_at"],reverse=True)
        return {"daily_usage":daily,"top_apps":[{"app_name":k[0],"child_id":k[1],"seconds":v,"duration_seconds":v} for k,v in sorted(top_apps.items(),key=lambda x:-x[1])[:30]],"blocked_events":blocked[:200]}

    @router.get("/dashboard")
    def dashboard(user=Depends(parent),db: DBSession=Depends(db_dependency)):
        children_rows = children(user,db)
        device_rows = devices(user,db)
        return {"family":auth_result(db,user)["family"],"children":children_rows,"devices":device_rows,
                "alerts":alerts(user,db),"requests":requests(user,db),
                "usage":{"today_seconds":sum(c["usage_today_seconds"] for c in children_rows),"online_devices":sum(d["online"] for d in device_rows)}}

    def download_artifacts():
        directory = settings.downloads_dir.resolve()
        manifest = directory / "manifest.json"
        if not manifest.is_file():
            return []
        try:
            content = json.loads(manifest.read_text(encoding="utf-8"))
            entries = content.get("artifacts",[])
            if not isinstance(entries,list):
                return []
        except (OSError,ValueError,AttributeError):
            return []
        verified = []
        for entry in entries[:20]:
            if not isinstance(entry,dict):
                continue
            name = entry.get("filename", "")
            if not isinstance(name,str) or not name or Path(name).name!=name or Path(name).suffix not in {".exe",".msi",".apk",".zip"}:
                continue
            path = directory / name
            if not path.is_file() or path.is_symlink():
                continue
            digest = hashlib.sha256()
            try:
                with path.open("rb") as stream:
                    for chunk in iter(lambda:stream.read(1024*1024),b""):
                        digest.update(chunk)
                size = path.stat().st_size
            except OSError:
                continue
            checksum = digest.hexdigest()
            if entry.get("sha256")!=checksum:
                continue
            artifact = {"filename":name,"platform":entry.get("platform"),"version":entry.get("version",__version__),
                        "sha256":checksum,"size_bytes":size,"signed":entry.get("signed") is True,
                        "url":f"/niduvia/downloads/{name}"}
            # A binary signature is not necessarily a commercial/trusted certificate.
            # Preserve the build manifest's explicit channel and signing explanation.
            for key,limit in (("channel",32),("signing",64),("label",160)):
                value = entry.get(key)
                if isinstance(value,str):
                    artifact[key] = "".join(c for c in value.strip() if ord(c)>=32 and ord(c)!=127)[:limit]
            verified.append(artifact)
        return verified

    @router.get("/downloads")
    def downloads(user=Depends(parent)):
        return {"version":__version__,"artifacts":download_artifacts()}

    @app.get("/niduvia/downloads/{filename}",include_in_schema=False)
    def download(filename: str,user=Depends(parent)):
        artifact = next((a for a in download_artifacts() if a["filename"]==filename),None)
        if not artifact:
            raise HTTPException(404,"Instalador no disponible o integridad no válida")
        return FileResponse(settings.downloads_dir / filename,filename=filename,headers={"Cache-Control":"private, no-store"})

    app.include_router(router)
    if settings.web_dir.is_dir():
        app.mount("/niduvia/assets",StaticFiles(directory=settings.web_dir),name="assets")

    @app.get("/",include_in_schema=False)
    def root():
        return RedirectResponse("/niduvia/",status_code=307)

    @app.get("/niduvia",include_in_schema=False)
    @app.get("/niduvia/",include_in_schema=False)
    def index():
        file = settings.web_dir / "index.html"
        if not file.is_file():
            raise HTTPException(503,"Panel web aún no instalado")
        return FileResponse(file,headers={"Cache-Control":"no-cache"})

    return app


# Factory deployment: uvicorn niduvia.main:create_app --factory
