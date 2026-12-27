"""Provider credentials and policy are private to the travel processes."""
import base64
from dataclasses import replace
import json
from pathlib import Path
import re
import shlex
import time
from urllib.parse import urlsplit

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey

from .quota import Failure, LIMITS, Demand
from .store import encode
from .transport import endpoint, fetch, http_error


# Name -> fixed HTTPS origin/path, field, compatible environment prefix + field.
SPEC = {
    "amap": ("restapi.amap.com", "api_key", "AMAP", "API_KEY"),
    "baidu_map": ("api.map.baidu.com", "ak", "BAIDU_MAP", "AK"),
    "tencent_map": ("apis.map.qq.com", "api_key", "TENCENT_MAP", "KEY"),
    "geoapify": ("api.geoapify.com", "api_key", "GEOAPIFY", "API_KEY"),
    "heigit_ors": ("api.heigit.org/openrouteservice", "api_key", "HEIGIT_ORS", "HEIGIT_API_KEY"),
    "tavily": ("api.tavily.com", "api_key", "TAVILY", "API_KEY"),
    "aviationstack": ("api.aviationstack.com/v1", "access_key", "AVIATIONSTACK", "API_KEY"),
    "qweather": ("", "credential_id", "QWEATHER", "CREDENTIAL_ID"),
}
WEATHER = {"api_host": "API_HOST", "project_id": "PROJECT_ID", "developer_id": "DEVELOPER_ID",
           "private_key_path": "JWT_PRIVATE_KEY_PATH"}
KEY_PARAM = {"amap": "key", "baidu_map": "ak", "tencent_map": "key", "geoapify": "apiKey",
             "aviationstack": "access_key"}
ORIGINS = {"open_meteo": "https://api.open-meteo.com"}
ADDITIONAL = {"notes", "rail", "source", *ORIGINS}


def read_object(path):
    try:
        if not path.is_file():
            return {}
        if path.stat().st_size > 100000:
            return None
        obj = json.loads(path.read_text(encoding="utf-8-sig"))
        return obj if isinstance(obj, dict) else None
    except (OSError, ValueError, RecursionError):
        return None


def read_env(path):
    try:
        if not path.is_file():
            return {}
        if path.stat().st_size > 100000:
            return {}
        data = {}
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            name, sep, raw = line.strip().removeprefix("export ").partition("=")
            name = name.strip()
            if not sep or not re.fullmatch(r"[A-Z0-9_]{3,64}", name):
                continue
            try:
                values = shlex.split(raw, comments=True)
            except ValueError:
                values = []
            value = values[0] if len(values) == 1 else None
            data[name] = value if name not in data or data[name] == value else None
        return data
    except (OSError, ValueError):
        return {}


def valid(value):
    return (isinstance(value, str) and 0 < len(value) <= 1536 and
            not re.search(r"[\x00-\x20\x7f]", value))


def token64(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=")


class Capabilities:
    FILES = ("providers.json", "providers.env", "qweather-private.pem", "travel-capabilities.json")

    def __init__(self, directory="/etc/along-travel", switches=None):
        self.root = Path(directory)
        self.fingerprints = self.stamps()
        self.providers, self.errors = {}, {}
        self.signer, self.jwt, self.expiry, self.issued = None, None, 0, 0
        parsed = read_object(self.root/self.FILES[0])
        primary = parsed.get("providers", {}) if isinstance(parsed,dict) else {}
        env = read_env(self.root/self.FILES[1])
        for name, (authority, field, prefix, suffix) in SPEC.items():
            item = primary.get(name, {}) if isinstance(primary, dict) else {}
            if not isinstance(item, dict):
                self.errors[name] = "invalid"
                continue
            fields = {"base_url": prefix+"_BASE_URL", field: suffix if suffix.startswith("HEIGIT_") else prefix+"_"+suffix}
            if name == "qweather":
                fields.update({k: prefix+"_"+v for k, v in WEATHER.items()})
            result, conflict = {}, False
            for key, env_name in fields.items():
                value = item.get(key, env.get(env_name))
                if key in item and env_name in env and item[key] != env[env_name]:
                    if not (key == "base_url" and str(item[key]).rstrip("/") == str(env[env_name]).rstrip("/")):
                        conflict = True
                result[key] = value
            if conflict:
                self.errors[name] = "conflict"
                continue
            if not all(valid(v) for v in result.values()):
                self.errors[name] = "missing"
                continue
            if name == "qweather":
                authority = result["api_host"]
                claims = item.get("jwt_claims", {})
                header = item.get("jwt_header", {})
                if (not re.fullmatch(r"[a-zA-Z0-9.-]{2,96}\.qweatherapi\.com", authority)
                        or not isinstance(claims, dict) or not isinstance(header, dict) or
                        header.get("alg", "EdDSA") != "EdDSA" or
                        header.get("kid", result[field]) != result[field] or
                        claims.get("sub", result["project_id"]) != result["project_id"] or
                        claims.get("iss", result["developer_id"]) != result["developer_id"]):
                    self.errors[name] = "invalid"
                    continue
                try:
                    path = self.root/self.FILES[2]
                    if path.is_symlink() or Path(result["private_key_path"]) != path or path.stat().st_size > 4096:
                        raise ValueError()
                    self.signer = serialization.load_pem_private_key(path.read_bytes(), password=None)
                    if not isinstance(self.signer, Ed25519PrivateKey):
                        raise ValueError()
                except Exception:
                    self.errors[name] = "credentials"
                    continue
            base = result["base_url"].rstrip("/")
            if base != "https://"+authority:
                self.errors[name] = "untrusted"
                continue
            self.providers[name] = result
        configuration = read_object(self.root/self.FILES[-1]) if switches is None else switches
        self.policy = configuration if isinstance(configuration,dict) else {}
        self.limits = dict(LIMITS)
        caps = self.policy.get("limits")
        for who, item in (caps.items() if isinstance(caps, dict) else []):
            if who not in LIMITS or not isinstance(item, dict):
                continue
            allowed = {}
            for k in ("day", "month", "job", "safety", "qps", "concurrent", "endpoint", "timeout"):
                if k in item and type(item[k]) is int and (0 if k in ("safety", "endpoint") else 1) <= item[k] <= (
                        60 if k in ("concurrent", "qps", "timeout") else 1000000):
                    allowed[k] = item[k]
            if who in ("rail", "notes", "wikimedia"):
                # The extra listener slots absorb service teardown, not fan-out.
                allowed.update(concurrent=1, qps=1)
            self.limits[who] = replace(LIMITS[who], **allowed)

    def stamps(self):
        rows = []
        for key in self.FILES:
            try:
                s = (self.root/key).stat()
                rows.append((s.st_ino, s.st_mtime_ns, s.st_size))
            except OSError:
                rows.append(None)
        return tuple(rows)

    def enabled(self, name, operation=None):
        if name == "atlas":
            return True
        p = self.policy
        if name == "wikimedia":
            # Part of the existing public Atlas reader. A deployment can
            # explicitly turn off remote media without disabling local files.
            providers = p.get("providers")
            info = providers.get(name, True) if isinstance(providers, dict) else True
            return self.stamps() == self.fingerprints and (info is True or
                isinstance(info, list) and bool(info) and (operation is None or operation in info))
        if p.get("enabled") is not True or self.stamps() != self.fingerprints:
            return False
        if name not in self.providers and name not in ADDITIONAL:
            return False
        policy = p.get("providers")
        info = policy.get(name) if isinstance(policy, dict) else None
        return info is True or isinstance(info, list) and bool(info) and (operation is None or operation in info)

    def jwt_value(self):
        now = int(time.time())
        if self.jwt is not None and self.issued <= now < self.expiry - 75:
            return self.jwt
        key = self.providers["qweather"]
        issued = now-30
        claims = dict(iss=key["developer_id"], sub=key["project_id"], iat=issued, exp=issued+900)
        msg = token64(encode(dict(alg="EdDSA", kid=key["credential_id"]))) + b"." + token64(encode(claims))
        self.jwt = (msg + b"." + token64(self.signer.sign(msg))).decode("ascii")
        self.issued, self.expiry = issued, issued+900
        return self.jwt

    def demand(self, store, who, operation, params, **kw):
        secret = self.providers[who][SPEC[who][1]] if who in self.providers else "default"
        # A deployment has one billing account per provider, with credentials
        # that can be reissued. Keep the old key identity for licensed results.
        return Demand(who, operation, params, credential=store.scope("subscription", who, secret),
                      interval=65. if (who,operation)==("aviationstack","air_future") else 0.,
                      version="8.0.2" if operation in ("air_future","poi") else "8.0.1", **kw)

    def call(self, broker, who, operation, params, path, query, *, ttl, parse, body=None,
             units=1, kind="request", priority=1, fresh=False, deadline=None, request=fetch, cache_only=False,
             accept=None, measure=None):
        billed = None
        d = self.demand(broker.store, who, operation, params, ttl=ttl, priority=priority,
                        units=units, kind=kind, accept=accept, billed=(lambda: billed) if measure else None)
        if not self.enabled(who, operation):
            raise Failure("disabled", sent=False)

        if cache_only:
            answer = broker.lookup(d)
            if answer is None:
                raise Failure("empty", sent=False)
            return answer

        def send(timeout):
            nonlocal billed
            billed = None
            if not self.enabled(who, operation):
                raise Failure("disabled", sent=False)
            headers, q = {}, dict(query)
            if who in SPEC:
                item = self.providers[who]
                secret = item[SPEC[who][1]]
                base = item["base_url"]
                if who in KEY_PARAM:
                    q[KEY_PARAM[who]] = secret
                elif who == "qweather":
                    headers["Authorization"] = "Bearer " + self.jwt_value()
                elif who == "tavily":
                    headers["Authorization"] = "Bearer " + secret
                elif who == "heigit_ors":
                    headers["Authorization"] = secret
                    if path.endswith("/geojson"):
                        headers["Accept"] = "application/geo+json"
            else:
                base = ORIGINS[who]
            detect = lambda value, status, retry: classify(who, value, status, retry, operation=operation)
            value = request(endpoint(base, path, q), timeout, hosts={urlsplit(base).hostname},
                            headers=headers, body=body, classify=detect)
            try:
                if measure:
                    # Price the provider receipt even when later geometry
                    # checks reject a route for display or navigation.
                    billed = measure(value)
                return parse(value)
            except (ValueError, TypeError, KeyError, AttributeError, IndexError, OverflowError):
                raise Failure("invalid") from None

        return broker.run(d, send, fresh=fresh, deadline=deadline)


def classify(who, data, status=200, retry=0, *, operation=None):
    error = data.get("error")
    code = ""
    if who=="baidu_map" and operation=="transit" and status==200 and not error:
        signal = str(data.get("status"))
        if signal=="1002":
            raise Failure("unsupported")
        if signal in ("1001","1003"):
            # DirectionLite may provide an independent taxi estimate even
            # when no transit itinerary is possible. Only that field is usable.
            result = data.get("result")
            quote = result.get("taxi") if isinstance(result,dict) else None
            if isinstance(quote,dict) and quote:
                return
            raise Failure("empty")
    if who == "amap":
        if str(data.get("status")) != "1":
            code = str(data.get("infocode") or "bad")
    elif who in ("baidu_map", "tencent_map"):
        if str(data.get("status")) != "0":
            code = str(data.get("status", "bad"))
    elif who == "qweather":
        code = str(data["code"]) if str(data.get("code", 200)) != "200" else ""
    if isinstance(error, dict):
        code = str(error.get("code") or error.get("type") or error.get("status") or "bad").split("/")[-1]
    elif error:
        code = "bad"
    if code:
        groups = {
            "amap": {"credentials": {"10001","10007","10013"}, "denied": {"10002","10005","10006","10008","10009","10012","10011","10026","10041","40001"},
                     "limited": {"10004","10014","10015","10016","10019","10020","10021"},
                     "exhausted": {"10003","10010","10028","10029","10044","10045"}, "empty": {"30001","30002","30003","30004","30005"}},
            "baidu_map": {"credentials": {"101","102","200","201","210","220","230"},
                          "denied": {"3","4","5","211","212","213","214","215","216","217","218","219","231","232","240"},
                          "limited": {"401","402"}, "exhausted": {"301","302"}, "empty": {"7","8","9"}},
            "tencent_map": {"credentials": {"301","311","312","313"}, "denied": {"110","111","112","113","114","320","321","322"},
                            "limited": {"120","122"}, "exhausted": {"121","123"}, "empty":{"346","347","348","373","374","375","376"}},
            "qweather": {"credentials":{"401","invalid-token","invalid-signature"}, "denied":{"403","forbidden"},
                         "exhausted":{"402","payment-required"}, "limited":{"429","too-many-requests"},
                         "empty":{"204","404","no-data"}},
            "aviationstack": {"credentials":{"invalid_access_key","missing_access_key","101"},
                "denied":{"function_access_restricted","https_access_restricted","105","106"},
                "exhausted":{"usage_limit_reached","104"}, "limited":{"rate_limit_reached"}}
        }
        for why, codes in groups.get(who, {}).items():
            if code in codes:
                raise Failure(why, after=max(61, retry) if code == "10004" else retry, shared=why in ("limited","exhausted","credentials"))
        if status == 200:
            raise Failure("invalid" if code not in ("bad","500","1","503") else "unavailable")
    http_error(status, retry)
