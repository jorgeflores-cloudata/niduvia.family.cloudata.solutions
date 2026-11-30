import threading
from concurrent.futures import ThreadPoolExecutor
import pytest
from niduvia import security


def test_password_work_is_memory_bounded_and_slot_recovers(monkeypatch):
    entered=threading.Event()
    release=threading.Event()
    real=security.hashlib.scrypt
    def waiting(*args,**kwargs):
        entered.set()
        assert release.wait(5)
        return b"x"*32
    monkeypatch.setattr(security.hashlib,"scrypt",waiting)
    with ThreadPoolExecutor(max_workers=1) as pool:
        future=pool.submit(security.hash_password,"long test password")
        assert entered.wait(2)
        try:
            with pytest.raises(security.AuthenticationBusy):
                security.hash_password("another test password")
        finally:
            release.set()
        assert future.result().startswith("scrypt$")
    monkeypatch.setattr(security.hashlib,"scrypt",real)
    encoded=security.hash_password("long test password")
    assert security.verify_password("long test password",encoded)
