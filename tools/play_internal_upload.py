"""Publish a signed Speakercast bundle to Google Play internal testing."""

import argparse
import json
import os
import re
import sys
from pathlib import Path
from urllib.parse import quote

PACKAGE = "com.maxkendall.speakercast"
TRACK = "internal"
HOST = "https://androidpublisher.googleapis.com"
EDITS = f"/androidpublisher/v3/applications/{PACKAGE}/edits"
SCOPE = "https://www.googleapis.com/auth/androidpublisher"


class ReleaseError(Exception):
    """A release failure safe to log."""


class PlayError(ReleaseError):
    def __init__(self, operation, response):
        super().__init__(f"{operation} returned HTTP {response.status_code}.")
        self.needs_review_flag = (
            response.status_code == 400 and "changesNotSentForReview" in response.text
        )
        self.duplicate_version = (
            response.status_code in (400, 403, 409)
            and re.search(
                r"version code(?: [0-9]+)? (?:that )?has already been used",
                response.text,
                re.IGNORECASE,
            )
            is not None
        )


def play_request(session, method, path, *, timeout=60, **kwargs):
    response = session.request(method, HOST + path, timeout=timeout, **kwargs)
    if not 200 <= response.status_code < 300:
        # Never log raw response bodies or authorization failures.
        raise PlayError(f"{method} {path}", response)
    return response.json() if response.content else {}


def used_version_codes(session, edit):
    codes = set()
    for endpoint in ("bundles", "apks"):
        artifacts = play_request(session, "GET", f"{edit}/{endpoint}")
        codes.update(
            int(artifact["versionCode"]) for artifact in artifacts.get(endpoint, [])
        )

    tracks = play_request(session, "GET", f"{edit}/tracks")
    for track in tracks.get("tracks", []):
        for release in track.get("releases", []):
            codes.update(int(code) for code in release.get("versionCodes", []))
    return codes


def upload_internal(session, bundle, version_name, version_code):
    edit_id = play_request(session, "POST", EDITS, json={})["id"]
    edit = f"{EDITS}/{quote(edit_id, safe='')}"
    try:
        codes = used_version_codes(session, edit)
        if version_code in codes:
            raise ReleaseError(
                f"versionCode {version_code} already exists on Google Play."
            )
        if codes and version_code < max(codes):
            raise ReleaseError(
                f"versionCode {version_code} must exceed Google Play versionCode {max(codes)}."
            )

        try:
            uploaded = play_request(
                session,
                "POST",
                f"/upload{edit}/bundles?uploadType=media",
                data=bundle,
                headers={"Content-Type": "application/octet-stream"},
                timeout=300,
            )
        except PlayError as error:
            if error.duplicate_version:
                raise ReleaseError(
                    f"versionCode {version_code} already exists on Google Play."
                ) from None
            raise
        if uploaded.get("versionCode") != version_code:
            raise ReleaseError(
                f"Google Play did not confirm the bundle's Gradle versionCode {version_code}."
            )

        play_request(
            session,
            "PUT",
            f"{edit}/tracks/{TRACK}",
            json={
                "track": TRACK,
                "releases": [
                    {
                        "name": version_name,
                        "versionCodes": [str(version_code)],
                        "status": "completed",
                    }
                ],
            },
        )
        # Preserve any review already in progress on the app.
        params = {"changesInReviewBehavior": "ERROR_IF_IN_REVIEW"}
        try:
            play_request(session, "POST", f"{edit}:commit", params=params)
        except PlayError as error:
            if not error.needs_review_flag:
                raise
            play_request(
                session,
                "POST",
                f"{edit}:commit",
                params={**params, "changesNotSentForReview": "true"},
            )
            print(
                "Google Play required changesNotSentForReview. Check release status in Play Console."
            )
    except Exception:
        try:
            play_request(session, "DELETE", edit)
        except (ReleaseError, OSError, ValueError):
            print(
                "::warning::Could not discard the uncommitted Google Play edit.",
                file=sys.stderr,
            )
        raise


def main():
    from google.auth.exceptions import GoogleAuthError
    from google.auth.transport.requests import AuthorizedSession
    from google.oauth2.service_account import Credentials

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("version_name")
    parser.add_argument("version_code", type=int)
    args = parser.parse_args()

    if args.version_code < 1:
        raise ReleaseError("versionCode must be positive.")
    raw = os.environ.get("PLAY_SERVICE_ACCOUNT_JSON", "")
    if not raw.strip():
        raise ReleaseError("Set the PLAY_SERVICE_ACCOUNT_JSON repository secret.")
    try:
        info = json.loads(raw)
        if not isinstance(info, dict) or info.get("type") != "service_account":
            raise ValueError
        credentials = Credentials.from_service_account_info(info, scopes=[SCOPE])
    except (GoogleAuthError, ValueError, KeyError, TypeError):
        raise ReleaseError(
            "PLAY_SERVICE_ACCOUNT_JSON must contain a valid service account key."
        ) from None

    try:
        with (
            args.bundle.open("rb") as bundle,
            AuthorizedSession(credentials, max_refresh_attempts=0) as session,
        ):
            upload_internal(session, bundle, args.version_name, args.version_code)
    except GoogleAuthError:
        raise ReleaseError(
            "Could not authenticate the Google Play service account."
        ) from None
    print(
        f"Committed Speakercast {args.version_name} (versionCode {args.version_code}) to Play internal testing."
    )


if __name__ == "__main__":
    try:
        main()
    except ReleaseError as error:
        sys.exit(f"::error::Play release failed. {error}")
    except (OSError, ValueError, KeyError, TypeError, AttributeError):
        sys.exit(
            "::error::Play release failed while reading the bundle, authenticating, or contacting Google Play."
        )
