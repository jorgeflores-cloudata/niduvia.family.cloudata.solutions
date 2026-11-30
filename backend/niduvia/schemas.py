from datetime import datetime, timezone
from typing import Literal
from urllib.parse import urlsplit
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError
import ipaddress
import math
import re
from pydantic import BaseModel, ConfigDict, EmailStr, Field, field_validator, model_validator


class Registration(BaseModel):
    name: str = Field(min_length=1, max_length=100)
    email: EmailStr
    password: str = Field(min_length=12, max_length=256)
    family_name: str = Field(min_length=1, max_length=100)

    @field_validator("name", "family_name", mode="before")
    @classmethod
    def trim_names(cls, value):
        return value.strip() if isinstance(value, str) else value


class SetupRegistration(Registration):
    token: str = Field(min_length=32, max_length=128)


class Login(BaseModel):
    email: EmailStr
    password: str = Field(min_length=1, max_length=256)


class ChildCreate(BaseModel):
    model_config = ConfigDict(str_strip_whitespace=True)
    name: str = Field(min_length=1, max_length=60)
    age: int = Field(ge=1, le=17)
    avatar_color: str = Field(default="#3157d5", pattern=r"^#[0-9a-fA-F]{6}$")


def normalize_domain(value: str) -> str:
    value = value.strip().lower().removeprefix("*.")
    if "://" in value:
        value = urlsplit(value).hostname or ""
    value = value.rstrip(".")
    try:
        value = value.encode("idna").decode("ascii")
    except UnicodeError as exc:
        raise ValueError("Dominio inválido") from exc
    if (len(value) > 253 or not value or any(
        not re.fullmatch(r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?", label) for label in value.split(".")
    )):
        raise ValueError("Dominio inválido; usa un dominio como ejemplo.com")
    try:
        ipaddress.ip_address(value)
    except ValueError:
        pass
    else:
        raise ValueError("Usa un dominio; el filtro DNS no puede bloquear una dirección IP directa")
    return value


class PolicyInput(BaseModel):
    model_config = ConfigDict(extra="ignore")
    version: int | None = Field(default=None, ge=1)
    timezone: str = "America/Lima"
    daily_limit_minutes: int = Field(default=120, ge=0, le=1440)
    bedtime_start: str = Field(default="21:00", pattern=r"^(?:[01]\d|2[0-3]):[0-5]\d$")
    bedtime_end: str = Field(default="07:00", pattern=r"^(?:[01]\d|2[0-3]):[0-5]\d$")
    blocked_apps: list[str] = Field(default_factory=list, max_length=200)
    app_limits: dict[str, int] = Field(default_factory=dict)
    blocked_domains: list[str] = Field(default_factory=list, max_length=500)
    allowed_domains: list[str] = Field(default_factory=list, max_length=500)
    blocked_categories: list[Literal["adult", "gambling", "social", "gaming", "video"]] = Field(default_factory=lambda: ["adult", "gambling"])
    safe_search: bool = True
    paused: bool = False
    location_enabled: bool = False

    @field_validator("timezone")
    @classmethod
    def valid_timezone(cls, value):
        try:
            ZoneInfo(value)
        except (ZoneInfoNotFoundError, ValueError) as exc:
            raise ValueError("Zona horaria inválida") from exc
        return value

    @field_validator("blocked_domains", "allowed_domains")
    @classmethod
    def valid_domains(cls, values):
        return sorted({normalize_domain(value) for value in values})

    @field_validator("blocked_apps")
    @classmethod
    def valid_apps(cls, values):
        if any(not value.strip() or len(value) > 255 or any(ord(c) < 32 for c in value) for value in values):
            raise ValueError("Identificador de aplicación inválido")
        return sorted({v.strip().lower() for v in values})

    @field_validator("app_limits")
    @classmethod
    def valid_app_limits(cls, values):
        if len(values) > 200 or any(not k.strip() or len(k) > 255 or any(ord(c) < 32 for c in k) or type(v) is not int or not 0 <= v <= 1440 for k,v in values.items()):
            raise ValueError("Límite de aplicación inválido")
        return {k.strip().lower(): v for k,v in values.items()}


class PairingInput(BaseModel):
    platform: Literal["windows", "android"]


class Enrollment(PairingInput):
    model_config = ConfigDict(str_strip_whitespace=True)
    code: str = Field(min_length=8, max_length=32)
    name: str = Field(min_length=1, max_length=100)
    agent_version: str = Field(min_length=1, max_length=32)
    user_sid: str | None = Field(default=None, max_length=184)


class ApplicationItem(BaseModel):
    id: str = Field(min_length=1,max_length=255,pattern=r"^[^\x00-\x1f]+$")
    name: str = Field(min_length=1,max_length=100,pattern=r"^[^\x00-\x1f]+$")


class Heartbeat(BaseModel):
    battery_level: int | None = Field(default=None, ge=0, le=100)
    permissions: dict[str, bool] = Field(default_factory=dict)
    agent_version: str = Field(min_length=1, max_length=32)
    status: str = Field(default="active", max_length=32)
    applied_policy_version: int = Field(default=0, ge=0)
    applications: list[ApplicationItem] = Field(default_factory=list,max_length=200)

    @field_validator("permissions")
    @classmethod
    def valid_permissions(cls, values):
        allowed = {"usage_access", "accessibility", "vpn", "location", "notifications", "device_admin", "service", "hosts_filter", "foreground_monitor", "battery_optimization_exempt"}
        if not values.keys() <= allowed:
            raise ValueError("Permiso no reconocido")
        return values


class AgentEvent(BaseModel):
    event_id: str = Field(min_length=1, max_length=100, pattern=r"^[A-Za-z0-9_.:-]+$")
    type: Literal["usage", "blocked_app", "blocked_web", "location", "sos", "permission_change"]
    occurred_at: datetime
    app_name: str | None = Field(default=None, max_length=255)
    domain: str | None = Field(default=None, max_length=253)
    duration_seconds: int = Field(default=0, ge=0, le=300)
    latitude: float | None = Field(default=None, ge=-90, le=90, allow_inf_nan=False)
    longitude: float | None = Field(default=None, ge=-180, le=180, allow_inf_nan=False)
    payload: dict = Field(default_factory=dict)

    @field_validator("occurred_at")
    @classmethod
    def valid_time(cls, value):
        if value.tzinfo is None:
            raise ValueError("La fecha debe incluir zona horaria")
        return value

    @field_validator("duration_seconds",mode="before")
    @classmethod
    def optional_duration(cls,value):
        return 0 if value is None else value

    @field_validator("payload",mode="before")
    @classmethod
    def optional_payload(cls,value):
        return {} if value is None else value

    @field_validator("domain")
    @classmethod
    def valid_domain(cls, value):
        return normalize_domain(value) if value else None

    @field_validator("payload")
    @classmethod
    def safe_payload(cls, value):
        # Deliberate data minimization: payload cannot become a channel for chats/content.
        allowed = {"accuracy_meters", "permission", "granted", "reason", "category"}
        if not value.keys() <= allowed or len(str(value)) > 1024:
            raise ValueError("Payload no permitido")
        accuracy = value.get("accuracy_meters")
        if accuracy is not None and (type(accuracy) not in {float,int} or not math.isfinite(accuracy) or not 0 <= accuracy <= 100000):
            raise ValueError("Precisión de ubicación inválida")
        if "granted" in value and type(value["granted"]) is not bool:
            raise ValueError("El estado del permiso debe ser booleano")
        for key,limit in (("reason",300),("category",64),("permission",64)):
            if key in value and (not isinstance(value[key],str) or len(value[key])>limit or any(ord(c)<32 for c in value[key])):
                raise ValueError("Metadato de evento inválido")
        return value

    @model_validator(mode="after")
    def required_fields(self):
        if self.type == "usage" and (not self.app_name or self.duration_seconds <= 0):
            raise ValueError("El uso requiere aplicación y duración")
        if self.type == "location" and (self.latitude is None or self.longitude is None):
            raise ValueError("Ubicación incompleta")
        return self


class EventBatch(BaseModel):
    events: list[AgentEvent] = Field(min_length=1, max_length=100)


class RequestInput(BaseModel):
    type: Literal["extra_time"] = "extra_time"
    minutes: int = Field(ge=1, le=240)
    reason: str = Field(default="", max_length=300)


class RequestApproval(BaseModel):
    minutes: int = Field(ge=1, le=240)


class FenceInput(BaseModel):
    model_config = ConfigDict(str_strip_whitespace=True)
    child_id: str
    name: str = Field(min_length=1, max_length=80)
    latitude: float = Field(ge=-90, le=90, allow_inf_nan=False)
    longitude: float = Field(ge=-180, le=180, allow_inf_nan=False)
    radius_meters: int = Field(ge=100, le=50000)
