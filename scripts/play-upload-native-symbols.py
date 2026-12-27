#!/usr/bin/env python3
"""
Uploads an app bundle's native libraries to Google Play as its native debug symbols, so the
Play Console stops warning "you've not uploaded debug symbols" for that version.

Usage: scripts/play-upload-native-symbols.py [--aab FILE] [--version-code N] [--zip-only] [--key FILE]

The only native code is Compose's prebuilt libandroidx.graphics.path.so, which Google ships
stripped, so AGP's ndk.debugSymbolLevel can't extract anything from it. The Console still accepts
the libraries themselves, zipped as <abi>/<lib>.so - this script does that through the Play
Developer API instead of App bundle explorer -> Downloads -> Native debug symbols.

Run it after the bundle for that versionCode has been uploaded to Play (any track) - the API
attaches symbols to a version Play already has.

Defaults: the AAB is app/dist/kat-<versionName>.aab and the versionCode is the one in
app/build.gradle.kts. The zip is also kept at app/dist/kat-<versionName>-native-symbols.zip.

Authentication uses a Google Cloud service account JSON key that has been invited in the Play
Console (Users and permissions) with at least "Release apps to testing tracks" for this app. Its
path comes from --key, else $PLAY_SERVICE_ACCOUNT_JSON, else
~/.config/kat/play-service-account.json. Keep it out of the repo. Needs openssl on PATH.
"""

import argparse
import base64
import json
import os
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request
import zipfile

PACKAGE = "com.odiousapps.kat"
APP_NAME = "kat"
API = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications/" + PACKAGE
UPLOAD_API = "https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/" + PACKAGE
SCOPE = "https://www.googleapis.com/auth/androidpublisher"
DEFAULT_KEY = os.path.expanduser("~/.config/kat/play-service-account.json")

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def die(message):
    print(message, file=sys.stderr)
    sys.exit(1)


def gradle_value(name):
    text = open(os.path.join(REPO, "app/build.gradle.kts"), encoding="utf-8").read()
    match = re.search(r"^\s*" + name + r'\s*=\s*"?([^"\s]+)"?', text, re.M)
    if not match:
        die(f"Can't find {name} in app/build.gradle.kts")
    return match.group(1)


def build_zip(aab, out):
    """Copies base/lib/<abi>/*.so out of the bundle into a zip laid out as <abi>/<lib>.so."""
    count = 0
    with zipfile.ZipFile(aab) as bundle, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as symbols:
        for name in bundle.namelist():
            match = re.fullmatch(r"base/lib/([^/]+)/([^/]+\.so)", name)
            if match:
                symbols.writestr(f"{match.group(1)}/{match.group(2)}", bundle.read(name))
                count += 1
    if count == 0:
        os.remove(out)
        die(f"No native libraries (base/lib/<abi>/*.so) in {aab} - nothing to upload")
    return count


def b64url(data):
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def access_token(key_path):
    """A service-account OAuth token: a JWT signed with the key via openssl, swapped at Google."""
    try:
        key = json.load(open(key_path, encoding="utf-8"))
    except FileNotFoundError:
        die(f"No service account key at {key_path} - pass --key or set PLAY_SERVICE_ACCOUNT_JSON")
    token_uri = key.get("token_uri", "https://oauth2.googleapis.com/token")
    now = int(time.time())
    header = b64url(json.dumps({"alg": "RS256", "typ": "JWT"}).encode())
    claims = b64url(json.dumps({
        "iss": key["client_email"], "scope": SCOPE, "aud": token_uri, "iat": now, "exp": now + 3600,
    }).encode())
    signing_input = f"{header}.{claims}".encode()
    # The private key goes to openssl through a 0600 temp file, never argv.
    with tempfile.NamedTemporaryFile("w", suffix=".pem", delete=False) as pem:
        os.chmod(pem.name, 0o600)
        pem.write(key["private_key"])
    try:
        signature = subprocess.run(
            ["openssl", "dgst", "-sha256", "-sign", pem.name],
            input=signing_input, capture_output=True, check=True,
        ).stdout
    except FileNotFoundError:
        die("openssl isn't installed")
    except subprocess.CalledProcessError as e:
        die("openssl couldn't sign with the service account key: " + e.stderr.decode().strip())
    finally:
        os.remove(pem.name)
    assertion = f"{header}.{claims}.{b64url(signature)}"
    body = urllib.parse.urlencode({
        "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": assertion,
    }).encode()
    return request("POST", token_uri, body, "application/x-www-form-urlencoded")["access_token"]


def request(method, url, body=None, content_type="application/json", token=None):
    headers = {"Content-Type": content_type}
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(url, data=body, method=method, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=300) as response:
            data = response.read()
            return json.loads(data) if data else {}
    except urllib.error.HTTPError as e:
        detail = e.read().decode(errors="replace")
        try:
            detail = json.loads(detail)["error"]["message"]
        except (ValueError, KeyError, TypeError):
            pass
        raise ApiError(e.code, detail) from None


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(f"HTTP {status}: {message}")
        self.status = status
        self.message = message


def upload(zip_path, version_code, token):
    edit = request("POST", f"{API}/edits", b"{}", token=token)["id"]
    try:
        url = f"{UPLOAD_API}/edits/{edit}/apks/{version_code}/deobfuscationFiles/nativeCode?uploadType=media"
        with open(zip_path, "rb") as f:
            request("POST", url, f.read(), "application/octet-stream", token)
        try:
            request("POST", f"{API}/edits/{edit}:commit", token=token)
        except ApiError as e:
            # An app with other changes waiting (or managed publishing on) refuses an edit that
            # would send them for review - symbols alone don't need review, so commit without it.
            if e.status != 400 or "changesNotSentForReview" not in e.message:
                raise
            request("POST", f"{API}/edits/{edit}:commit?changesNotSentForReview=true", token=token)
    except BaseException:
        try:
            request("DELETE", f"{API}/edits/{edit}", token=token)
        except ApiError:
            pass
        raise


def main():
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    parser.add_argument("--aab", help="bundle to take the libraries from")
    parser.add_argument("--version-code", type=int, help="Play versionCode to attach the symbols to")
    parser.add_argument("--zip-only", action="store_true", help="only build the zip, don't upload")
    parser.add_argument("--key", help="service account JSON key")
    args = parser.parse_args()

    version_name = "v" + gradle_value("versionName")
    version_code = args.version_code or int(gradle_value("versionCode"))
    aab = args.aab or os.path.join(REPO, f"app/dist/{APP_NAME}-{version_name}.aab")
    if not os.path.isfile(aab):
        die(f"No bundle at {aab} - build it first or pass --aab")

    zip_path = os.path.join(REPO, f"app/dist/{APP_NAME}-{version_name}-native-symbols.zip")
    if args.aab:
        zip_path = os.path.splitext(os.path.abspath(args.aab))[0] + "-native-symbols.zip"
    count = build_zip(aab, zip_path)
    print(f"Zipped {count} native libraries to {zip_path}")
    if args.zip_only:
        return

    key = args.key or os.environ.get("PLAY_SERVICE_ACCOUNT_JSON") or DEFAULT_KEY
    try:
        upload(zip_path, version_code, access_token(key))
    except ApiError as e:
        hint = ""
        if e.status == 404:
            hint = f"\nIs versionCode {version_code} uploaded to Play yet?"
        elif e.status in (401, 403):
            hint = "\nHas the service account been given access to this app in the Play Console?"
        die(f"Upload failed - {e}{hint}")
    print(f"Uploaded native debug symbols for versionCode {version_code}")


if __name__ == "__main__":
    main()
