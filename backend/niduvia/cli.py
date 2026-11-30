"""Administrative actions. Passwords only through an interactive prompt or stdin."""
import argparse
import getpass
import json
import sys
import time
from datetime import datetime, timezone
from sqlalchemy import func, select
from .config import Settings
from .database import check_schema, make_engine, migrate, session_factory
from .models import Family, SetupToken, User
from .schemas import Registration
from .security import hash_password, new_token, token_hash


def main():
    parser = argparse.ArgumentParser(description="Niduvia database and initial owner setup")
    sub = parser.add_subparsers(dest="command",required=True)
    sub.add_parser("migrate")
    sub.add_parser("init-db")
    setup = sub.add_parser("issue-setup-token")
    setup.add_argument("--minutes",type=int,default=30,choices=range(1,121),metavar="1..120")
    admin = sub.add_parser("create-admin")
    admin.add_argument("--email")
    admin.add_argument("--name")
    admin.add_argument("--family-name")
    admin.add_argument("--password-stdin",action="store_true")
    args = parser.parse_args()
    settings = Settings()
    settings.validate()
    engine = make_engine(settings.database_url)
    if args.command in {"migrate","init-db"}:
        migrate(engine)
        print("Niduvia schema 1.0.0 ready (additive migration).")
        return
    check_schema(engine)
    with session_factory(engine)() as db:
        if args.command == "issue-setup-token":
            if db.scalar(select(func.count()).select_from(User)):
                raise SystemExit("Initial setup is already completed; no bootstrap token issued.")
            token = new_token()
            expires = time.time()+args.minutes*60
            db.add(SetupToken(token_hash=token_hash(token),expires_at=expires))
            db.commit()
            print(json.dumps({"setup_url":settings.public_url+"/#setup="+token,
                              "expires_at":datetime.fromtimestamp(expires,timezone.utc).isoformat()}))
            return
        email = args.email or input("Owner email: ")
        name = args.name or input("Owner name: ")
        family_name = args.family_name or input("Family name: ")
        password = sys.stdin.readline().rstrip("\r\n") if args.password_stdin else getpass.getpass("Password (minimum 12 characters): ")
        data = Registration(email=email,name=name,family_name=family_name,password=password)
        if db.scalar(select(User).where(User.email==str(data.email).lower())):
            raise SystemExit("An account with that email already exists. Nothing changed.")
        family = Family(name=data.family_name)
        db.add(family)
        db.flush()
        db.add(User(family_id=family.id,name=data.name,email=str(data.email).lower(),password_hash=hash_password(data.password)))
        db.commit()
        print("Owner account created. Password was not logged.")


if __name__ == "__main__":
    main()
