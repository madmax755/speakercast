import io
import unittest
from unittest.mock import Mock, call, patch

from play_internal_upload import EDITS, HOST, ReleaseError, upload_internal

EDIT = f"{HOST}{EDITS}/test-edit"
COMMIT_PARAMS = {"changesInReviewBehavior": "ERROR_IF_IN_REVIEW"}


def response(payload=None, *, status=200, text=""):
    return Mock(
        status_code=status,
        content=bool(payload),
        text=text,
        **{"json.return_value": payload},
    )


class PlayInternalUploadTest(unittest.TestCase):
    def setUp(self):
        self.session = Mock()
        self.bundle = io.BytesIO(b"mock AAB")
        self.preflight = [
            response({"id": "test-edit"}),
            response({"bundles": [{"versionCode": 2}]}),
            response({"apks": [{"versionCode": 1}]}),
            response(
                {
                    "tracks": [
                        {"track": "internal", "releases": [{"versionCodes": ["2"]}]},
                        {"track": "alpha", "releases": [{"versionCodes": ["2"]}]},
                    ]
                }
            ),
        ]

    def upload(self, code=3):
        upload_internal(self.session, self.bundle, "1.0.2", code)

    def test_uploads_and_commits_a_completed_internal_release(self):
        self.session.request.side_effect = self.preflight + [
            response({"versionCode": 3}),
            response(),
            response(),
        ]

        self.upload()

        self.assertEqual(
            self.session.request.call_args_list,
            [
                call("POST", HOST + EDITS, timeout=60, json={}),
                call("GET", f"{EDIT}/bundles", timeout=60),
                call("GET", f"{EDIT}/apks", timeout=60),
                call("GET", f"{EDIT}/tracks", timeout=60),
                call(
                    "POST",
                    f"{HOST}/upload{EDITS}/test-edit/bundles?uploadType=media",
                    timeout=300,
                    data=self.bundle,
                    headers={"Content-Type": "application/octet-stream"},
                ),
                call(
                    "PUT",
                    f"{EDIT}/tracks/internal",
                    timeout=60,
                    json={
                        "track": "internal",
                        "releases": [
                            {
                                "name": "1.0.2",
                                "versionCodes": ["3"],
                                "status": "completed",
                            }
                        ],
                    },
                ),
                call("POST", f"{EDIT}:commit", timeout=60, params=COMMIT_PARAMS),
            ],
        )

    def test_rejects_version_codes_already_uploaded_as_bundles_or_apks(self):
        for code in (1, 2):
            with self.subTest(code=code):
                self.session.request.reset_mock()
                self.session.request.side_effect = self.preflight + [
                    response(status=204)
                ]
                with self.assertRaisesRegex(
                    ReleaseError, f"versionCode {code} already exists"
                ):
                    self.upload(code)
                self.assert_edit_discarded_before_upload()

    def test_rejects_a_code_below_the_highest_code_on_another_track(self):
        self.preflight[-1] = response(
            {
                "tracks": [
                    {"track": "alpha", "releases": [{"versionCodes": ["10"]}]},
                ]
            }
        )
        self.session.request.side_effect = self.preflight + [response(status=204)]
        with self.assertRaisesRegex(
            ReleaseError, "versionCode 3 must exceed Google Play versionCode 10"
        ):
            self.upload()
        self.assert_edit_discarded_before_upload()

    def test_rejects_a_bundle_with_a_different_version_code(self):
        self.session.request.side_effect = self.preflight + [
            response({"versionCode": 4}),
            response(status=204),
        ]
        with self.assertRaisesRegex(ReleaseError, "did not confirm.*versionCode 3"):
            self.upload()
        self.assertEqual(self.session.request.call_count, 6)
        self.session.request.assert_called_with("DELETE", EDIT, timeout=60)

    def test_reports_duplicate_when_play_rejects_an_unlisted_version(self):
        self.session.request.side_effect = self.preflight + [
            response(
                status=403,
                text="APK specifies a version code that has already been used.",
            ),
            response(status=204),
        ]
        with self.assertRaisesRegex(ReleaseError, "versionCode 3 already exists"):
            self.upload()
        self.assertEqual(self.session.request.call_count, 6)
        self.session.request.assert_called_with("DELETE", EDIT, timeout=60)

    def test_failed_commit_discards_edit_and_omits_response_body(self):
        self.session.request.side_effect = self.preflight + [
            response({"versionCode": 3}),
            response(),
            response(status=403, text="sensitive server response"),
            response(status=204),
        ]
        with self.assertRaisesRegex(ReleaseError, r":commit returned HTTP 403\.$"):
            self.upload()
        self.assertEqual(self.session.request.call_count, 8)
        self.session.request.assert_called_with("DELETE", EDIT, timeout=60)

    @patch("builtins.print")
    def test_commit_retries_when_play_requires_the_review_flag(self, log):
        self.session.request.side_effect = self.preflight + [
            response({"versionCode": 3}),
            response(),
            response(status=400, text="Set changesNotSentForReview"),
            response(),
        ]
        self.upload()
        self.assertEqual(
            self.session.request.call_args_list[-2:],
            [
                call("POST", f"{EDIT}:commit", timeout=60, params=COMMIT_PARAMS),
                call(
                    "POST",
                    f"{EDIT}:commit",
                    timeout=60,
                    params={**COMMIT_PARAMS, "changesNotSentForReview": "true"},
                ),
            ],
        )
        log.assert_called_once()

    def assert_edit_discarded_before_upload(self):
        self.assertEqual(self.session.request.call_count, 5)
        self.session.request.assert_called_with("DELETE", EDIT, timeout=60)


if __name__ == "__main__":
    unittest.main()
