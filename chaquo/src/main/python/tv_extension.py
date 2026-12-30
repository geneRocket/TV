"""Cache only GET requests to declared spider extensions, preserving their URL."""
import hashlib
import json
import os
import time

import requests

from app import refresh, writeFile


def install():
    from com.github.catvod.net import ExtensionCache
    from com.github.catvod.utils import InterfaceCache

    if not getattr(requests.Session.send, "_tv_extension", False):
        requests.Session.send = wrap(requests.Session.send, ExtensionCache.registered, InterfaceCache)


def save(path, response):
    if response.status_code != 200:
        return
    data = response.content
    if not data.strip() or len(data) > 4 * 1024 * 1024:
        return
    if data.lstrip().lower().startswith((b"<html", b"<!doctype", b"<head", b"<body")):
        return
    try:
        if data.lstrip().startswith((b"{", b"[")):
            json.loads(data)
        meta = [response.url, response.headers.get("Content-Type"), response.encoding]
        writeFile(path, json.dumps(meta).encode() + b"\n" + data)
    except (ValueError, OSError):
        pass


def header_text(value):
    # HTTP header strings use Latin-1. Map every byte losslessly for the key only.
    if isinstance(value, bytes):
        return value.decode("latin-1")
    if isinstance(value, str):
        return value
    raise TypeError("Unsupported HTTP header type")


def wrap(send, registered, policy):
    def cached(session, request, **kwargs):
        if (request.method != "GET" or request.body is not None or kwargs.get("stream")
                or "Range" in request.headers or not registered(request.url)):
            return send(session, request, **kwargs)
        ttl = policy.ttl()
        if not ttl:
            return send(session, request, **kwargs)
        try:
            headers = sorted((header_text(k), header_text(v)) for k, v in request.headers.items())
            key = json.dumps([request.url, headers]).encode()
        except (TypeError, ValueError):
            return send(session, request, **kwargs)
        path = os.path.join(str(policy.directory("py").getAbsolutePath()), hashlib.sha256(key).hexdigest() + ".ext")
        try:
            with open(path, "rb") as f:
                url, mime, encoding = json.loads(f.readline())
                data = f.read()
                age = (time.time() - os.fstat(f.fileno()).st_mtime) * 1000
        except (OSError, ValueError):
            response = send(session, request, **kwargs)
            save(path, response)
            return response
        if not 0 <= age < ttl:
            copy = request.copy()

            def update():
                with requests.Session() as worker:
                    with send(worker, copy, **kwargs) as response:
                        if policy.ttl() and registered(copy.url):
                            save(path, response)
            refresh(path, update)
        response = requests.Response()
        response.status_code = 200
        response.url, response.request, response.encoding = url, request, encoding
        if mime:
            response.headers["Content-Type"] = mime
        response._content, response._content_consumed = data, True
        return response

    cached._tv_extension = True
    return cached
