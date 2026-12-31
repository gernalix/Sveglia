"""Validazione completa delle operazioni replicate e dei relativi limiti."""
import json

from .model import (
    TARGETS,
    integer,
    keys,
    policy,
    require,
    rule,
    spec,
    valid_id,
    valid_key,
)

STATES = {"received", "scheduled", "unverified", "fired", "stopped", "missed", "failed", "cancelled"}


def encode(obj):
    return json.dumps(obj, sort_keys=True, ensure_ascii=False, separators=(",", ":"), allow_nan=False)


def check_config(key, data):
    namespace, _, identifier = key.partition(":")
    require(namespace in ("manual", "policy", "rule") and valid_id(identifier))
    if namespace == "policy":
        require(valid_key(identifier))
    if data is None:
        return
    if namespace == "manual":
        keys(data, "title at spec origin")
        require(isinstance(data["title"], str) and 1 <= len(data["title"]) <= 300)
        require(integer(data["at"], 1, 253402300799999))
        require(isinstance(data["origin"], str) and 0 < len(data["origin"]) <= 300)
        settings = spec(data["spec"])
        require(settings["id"] == identifier and settings["m"] == 0 and settings["a"] == "start")
    elif namespace == "rule":
        require(rule(data)["id"] == identifier)
    else:
        require(policy(data)["key"] == identifier)


def check_op(op, role):
    keys(op, "id kind key base data")
    require(valid_id(op["id"]) and integer(op["base"]))
    key, kind, data = op["key"], op["kind"], op["data"]
    require(isinstance(key, str) and isinstance(kind, str))
    require(len(encode(op).encode()) <= 32768)
    if kind == "config":
        check_config(key, data)
    elif kind == "stop":
        direct = isinstance(data, dict) and "direct" in data
        keys(data, "at direct" if direct else "at")
        if direct:
            require(role == "android" and data["direct"] is True)
        require(valid_key(key) and integer(data["at"], 1))
    elif kind == "telemetry":
        keys(data, "at state target code")
        require(valid_key(key) and integer(data["at"], 1))
        require(isinstance(data["state"], str) and data["state"] in STATES)
        require(data["target"] in TARGETS and (data["target"] == role or (role == "android" and data["target"] == "band")))
        require(data["target"] != "band" or data["state"] in ("unverified", "failed"))
        require(data["code"] is None or valid_id(data["code"]))
    elif kind == "ack":
        keys(data, "at state")
        require(valid_id(key) and integer(data["at"], 1))
        require(data["state"] in ("received", "applied", "failed"))
    else:
        raise ValueError("Operazione non supportata")
    if kind != "config":
        require(op["base"] == 0)
