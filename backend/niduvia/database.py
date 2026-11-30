from sqlalchemy import create_engine, event, select, text
from sqlalchemy.orm import sessionmaker
from sqlalchemy.pool import StaticPool
import math
from .models import Base, SchemaVersion

SCHEMA_VERSION = "1.0.0"


def make_engine(url: str):
    options = {"pool_pre_ping": True}
    if url.startswith("sqlite"):
        options["connect_args"] = {"check_same_thread": False}
        if ":memory:" in url:
            options["poolclass"] = StaticPool
    else:
        options.update(pool_size=5, max_overflow=5, pool_recycle=1800)
    engine = create_engine(url, **options)
    if url.startswith("sqlite"):
        @event.listens_for(engine, "connect")
        def foreign_keys(connection, _):
            connection.execute("PRAGMA foreign_keys=ON")
            connection.create_function("floor", 1, math.floor, deterministic=True)
    return engine


def migrate(engine):
    """Initial additive migration, guarded by a PostgreSQL advisory lock."""
    with engine.begin() as connection:
        if engine.dialect.name == "postgresql":
            connection.execute(text("SELECT pg_advisory_xact_lock(1746380291)"))
        Base.metadata.create_all(connection)
        version = connection.execute(select(SchemaVersion.version).where(SchemaVersion.id == 1)).scalar_one_or_none()
        if version and version != SCHEMA_VERSION:
            raise RuntimeError(f"Unsupported schema version {version}; no automatic downgrade")
        if version is None:
            connection.execute(SchemaVersion.__table__.insert().values(id=1, version=SCHEMA_VERSION))


def check_schema(engine):
    try:
        with engine.connect() as connection:
            version = connection.execute(select(SchemaVersion.version).where(SchemaVersion.id == 1)).scalar_one_or_none()
    except Exception as exc:
        raise RuntimeError("Database schema missing; run python -m niduvia.cli migrate") from exc
    if version != SCHEMA_VERSION:
        raise RuntimeError("Database schema does not match application version")


def session_factory(engine):
    return sessionmaker(bind=engine, expire_on_commit=False)
