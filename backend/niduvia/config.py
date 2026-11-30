"""Explicit deployment settings. Production never falls back to a local database."""
from dataclasses import dataclass, field
import os
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[2]


def flag(name: str, default: bool = False) -> bool:
    return os.getenv(name, str(default)).lower() in {"1", "true", "yes"}


@dataclass
class Settings:
    environment: str = field(default_factory=lambda: os.getenv("NIDUVIA_ENV", "production"))
    database_url: str = field(default_factory=lambda: os.getenv("NIDUVIA_DATABASE_URL", ""))
    public_url: str = field(default_factory=lambda: os.getenv("NIDUVIA_PUBLIC_URL", "https://family.cloudata.solutions/niduvia").rstrip("/"))
    allow_registration: bool = field(default_factory=lambda: flag("NIDUVIA_ALLOW_REGISTRATION"))
    auto_migrate: bool = field(default_factory=lambda: flag("NIDUVIA_AUTO_MIGRATE"))
    cookie_name: str = "niduvia_session"
    session_days: int = 7
    web_dir: Path = field(default_factory=lambda: Path(os.getenv("NIDUVIA_WEB_DIR", str(ROOT / "web"))))
    downloads_dir: Path = field(default_factory=lambda: Path(os.getenv("NIDUVIA_DOWNLOADS_DIR", str(ROOT / "artifacts" / "public"))))

    def validate(self) -> None:
        if self.environment not in {"production", "development", "test"}:
            raise RuntimeError("NIDUVIA_ENV must be production, development or test")
        if not self.database_url:
            raise RuntimeError("NIDUVIA_DATABASE_URL is required")
        if self.database_url.startswith("postgresql://"):
            self.database_url = self.database_url.replace("postgresql://", "postgresql+psycopg://", 1)
        if self.environment == "production":
            if not self.database_url.startswith("postgresql+psycopg://"):
                raise RuntimeError("Production requires PostgreSQL")
            if not self.public_url.startswith("https://"):
                raise RuntimeError("Production requires HTTPS NIDUVIA_PUBLIC_URL")
            if self.auto_migrate:
                raise RuntimeError("Run migrations explicitly before starting production")
        elif not self.database_url.startswith(("sqlite:", "postgresql+psycopg://")):
            raise RuntimeError("Unsupported database URL")
        try:
            public = urlsplit(self.public_url)
            valid_url = (public.scheme in {"https", "http"} and public.hostname and public.username is None
                         and public.password is None and not public.query and not public.fragment)
            public.port  # Validate a supplied port without silently accepting malformed URLs.
        except ValueError as exc:
            raise RuntimeError("NIDUVIA_PUBLIC_URL is invalid") from exc
        if not valid_url:
            raise RuntimeError("NIDUVIA_PUBLIC_URL must be an HTTP(S) origin and /niduvia path")
        if public.path.rstrip("/") != "/niduvia":
            raise RuntimeError("NIDUVIA_PUBLIC_URL must end in /niduvia")

    @property
    def origin(self) -> str:
        u = urlsplit(self.public_url)
        return f"{u.scheme}://{u.netloc}"

    @property
    def secure_cookie(self) -> bool:
        return self.public_url.startswith("https://")
