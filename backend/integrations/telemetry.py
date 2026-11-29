"""Content-free telemetry. Never pass prompts, HTTP bodies or exception messages here."""
from contextlib import contextmanager
from contextvars import ContextVar
from datetime import datetime, timezone
import functools
import json
import logging
import os
import re
import threading
import time
import traceback
import uuid
from logging.handlers import RotatingFileHandler

context = ContextVar("telemetry_context", default={})
FIELDS = frozenset("operation_id request_id job_id notification_id component feature stage result attempt duration_ms elapsed_ms method route http_status error_code error_type reason model prompt_version count bytes cache_hit queue_wait_ms".split())


class LocalLogHandler(RotatingFileHandler):
    """Per-process JSONL log. A full file is gzipped into archive/ instead of being overwritten.

    The dashboard reads only the live files at the top level, so it stays fast; archive/ keeps
    the whole period (for example a beta week) for later analysis, pruned after retention_days.
    """

    def __init__(self, directory, max_bytes=5 * 1024 * 1024, retention_days=30):
        from pathlib import Path
        path = Path(directory)
        path.mkdir(parents=True, exist_ok=True)
        self.archive_dir = path / "archive"
        self.retention_days = retention_days
        # backupCount=1 only enables rollover; the rotator moves the file to the archive instead.
        super().__init__(path / f"{os.getpid()}.jsonl", maxBytes=max_bytes,
                         backupCount=1, encoding="utf-8", delay=True)
        self.rotator = self.archive

    def archive(self, source, _destination):
        import gzip
        import shutil
        from pathlib import Path
        self.archive_dir.mkdir(parents=True, exist_ok=True)
        stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%S%fZ")
        target = self.archive_dir / f"{Path(source).stem}-{stamp}.jsonl.gz"
        with open(source, "rb") as raw, gzip.open(target, "wb") as packed:
            shutil.copyfileobj(raw, packed)
        os.remove(source)
        self.prune()

    def prune(self):
        if not self.retention_days:
            return
        cutoff = time.time() - self.retention_days * 86400
        for old in self.archive_dir.glob("*.jsonl.gz"):
            try:
                if old.stat().st_mtime < cutoff:
                    old.unlink()
            except OSError:
                pass  # Another process may have pruned it first.


def identifier(value=None):
    try:
        return str(uuid.UUID(str(value)))
    except (ValueError, TypeError, AttributeError):
        return str(uuid.uuid4())


def emit(stage, **fields):
    record = {**context.get(), **fields, "stage": stage}
    logging.getLogger("talkdock.telemetry").info("event", extra={"telemetry": record})


class JsonFormatter(logging.Formatter):
    def format(self, record):
        from django.conf import settings
        if not hasattr(record, "telemetry_event_id"):
            record.telemetry_event_id = str(uuid.uuid4())
        data = {"schema_version": 1, "event_id": record.telemetry_event_id,
                "timestamp": datetime.fromtimestamp(record.created, timezone.utc).isoformat(),
                "environment": settings.TELEMETRY_ENVIRONMENT, "server_version": settings.TELEMETRY_VERSION,
                "component": record.name, "service": os.getenv("TELEMETRY_SERVICE", "api"),
                "pid": record.process, "thread": record.threadName, "level": record.levelname}
        source = getattr(record, "telemetry", {})
        data.update({key: value for key, value in source.items() if key in FIELDS and
                     (value is None or isinstance(value, (str, int, float, bool)))})
        # Third-party exceptions can contain family text and credentials. Preserve frames only.
        if record.exc_info:
            data["error_type"] = record.exc_info[0].__name__
            data["stack"] = [{"file": os.path.basename(f.filename), "line": f.lineno, "function": f.name}
                             for f in traceback.extract_tb(record.exc_info[2])]
        if not source:
            data["stage"] = "library_error" if record.levelno >= logging.ERROR else "library_log"
        return json.dumps(data, ensure_ascii=False, allow_nan=False)


@contextmanager
def bind(**fields):
    token = context.set({**context.get(), **fields})
    try:
        yield
    finally:
        context.reset(token)


@contextmanager
def stage(name, **fields):
    start = time.perf_counter()
    result, error_type = "success", None
    try:
        yield
    except BaseException as error:
        result = "timeout" if isinstance(error, TimeoutError) else "error"
        error_type = type(error).__name__
        raise
    finally:
        emit(name, **fields, result=result, error_type=error_type,
             duration_ms=round((time.perf_counter() - start) * 1000, 3))


def measured(name):
    def decorate(fn):
        if __import__("inspect").iscoroutinefunction(fn):
            @functools.wraps(fn)
            async def async_call(*args, **kwargs):
                with stage(name):
                    return await fn(*args, **kwargs)
            return async_call
        @functools.wraps(fn)
        def call(*args, **kwargs):
            with stage(name):
                return fn(*args, **kwargs)
        return call
    return decorate


class RequestMiddleware:
    def __init__(self, get_response):
        self.get_response = get_response

    def __call__(self, request):
        request_id = request.headers.get("X-Request-ID", "")
        # nginx's $request_id is a 32-digit hex value; UUID also supports direct dev requests.
        request_id = request_id if re.fullmatch(r"[a-fA-F0-9]{32}|[a-fA-F0-9-]{36}", request_id) else identifier()
        operation_id = identifier(request.headers.get("X-Operation-ID"))
        with bind(component="django", operation_id=operation_id, request_id=request_id):
            started = time.perf_counter()
            response = self.get_response(request)
            route = getattr(request.resolver_match, "route", None) or "unmatched"
            status = response.status_code
            emit("http_request", method=request.method, route=route, http_status=status,
                 result="error" if status >= 400 else "success",
                 error_code=f"http_{status}" if status >= 400 else None,
                 duration_ms=round((time.perf_counter() - started) * 1000, 3))
            response["X-Request-ID"] = request_id
            response["X-Operation-ID"] = operation_id
            return response


_runtime_lock = threading.Lock()
_runtime = {}


def runtime(component, **values):
    """Cross-process, content-free gauges; exporter ignores snapshots from dead processes."""
    from django.conf import settings
    from pathlib import Path
    directory = settings.TELEMETRY_STATE_DIR
    if not directory:
        return
    try:
        with _runtime_lock:
            _runtime.setdefault(component, {}).update(values)
            path = Path(directory)
            path.mkdir(parents=True, exist_ok=True)
            destination = path / f"{os.getpid()}.json"
            temporary = path / f"{os.getpid()}.tmp"
            temporary.write_text(json.dumps({"pid": os.getpid(), "updated": time.time(), "components": _runtime}))
            temporary.replace(destination)
    except OSError:
        logging.getLogger(__name__).exception("runtime snapshot failed")
