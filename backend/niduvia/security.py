"""Password hashing, opaque credentials and bounded per-process rate limiting."""
import hashlib
import hmac
import secrets
import threading
import time
from collections import deque

_HASH_SLOTS = threading.BoundedSemaphore(1)


class AuthenticationBusy(RuntimeError):
    """A bounded CPU/memory budget protects the shared production VM."""


def _scrypt(password: str, salt: bytes) -> bytes:
    if not _HASH_SLOTS.acquire(blocking=False):
        raise AuthenticationBusy("Password verification is busy")
    try:
        return hashlib.scrypt(password.encode(),salt=salt,n=131072,r=8,p=1,maxmem=256*1024*1024,dklen=32)
    finally:
        _HASH_SLOTS.release()


def hash_password(password: str) -> str:
    salt = secrets.token_bytes(16)
    digest = _scrypt(password,salt)
    return f"scrypt$131072$8$1${salt.hex()}${digest.hex()}"


def verify_password(password: str, encoded: str) -> bool:
    try:
        name, n, r, p, salt, expected = encoded.split("$")
        if name != "scrypt" or (int(n), int(r), int(p)) != (131072, 8, 1):
            return False
        result = _scrypt(password,bytes.fromhex(salt))
        return hmac.compare_digest(result.hex(), expected)
    except (ValueError, TypeError):
        return False


def token_hash(value: str) -> str:
    return hashlib.sha256(value.encode()).hexdigest()


def new_token() -> str:
    return secrets.token_urlsafe(32)


class RateLimiter:
    def __init__(self):
        self.buckets: dict[str, deque] = {}
        self.lock = threading.Lock()

    def hit(self, key: str, limit: int, window: int) -> bool:
        now = time.monotonic()
        with self.lock:
            if len(self.buckets) > 50000:
                self.buckets = {k: v for k, v in self.buckets.items() if v and v[-1] > now - 3600}
            bucket = self.buckets.setdefault(key, deque())
            while bucket and bucket[0] <= now - window:
                bucket.popleft()
            if len(bucket) >= limit:
                return False
            bucket.append(now)
            return True


class RequestBodyLimit:
    """Cap streamed/chunked JSON before downstream parsers allocate it."""
    def __init__(self, app, limit=524288):
        self.app,self.limit=app,limit

    async def __call__(self, scope, receive, send):
        if scope["type"]!="http" or not scope.get("path","").startswith("/niduvia/api") or scope.get("method") not in {"POST","PUT","PATCH"}:
            return await self.app(scope,receive,send)
        buffered=[]
        total=0
        while True:
            message=await receive()
            buffered.append(message)
            if message["type"]=="http.disconnect":
                return
            total+=len(message.get("body",b""))
            if total>self.limit:
                from starlette.responses import JSONResponse
                return await JSONResponse({"detail":"La solicitud es demasiado grande"},status_code=413)(scope,receive,send)
            if not message.get("more_body",False):
                break
        async def replay():
            if buffered:
                return buffered.pop(0)
            return await receive()
        await self.app(scope,replay,send)
