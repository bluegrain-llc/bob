import contextlib
import io
import sys
import unittest
from unittest.mock import patch

import ci_gradle


class CiGradleTest(unittest.TestCase):
    def test_real_subprocess_streams_both_outputs_and_preserves_arguments(self):
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            code, throttled = ci_gradle.run_attempt([
                sys.executable, "-c",
                "import sys; print(sys.argv[1]); print('failure', file=sys.stderr); sys.exit(7)",
                "argument with spaces",
            ])
        self.assertEqual(code, 7)
        self.assertFalse(throttled)
        self.assertIn("argument with spaces\n", output.getvalue())
        self.assertIn("failure\n", output.getvalue())

    def test_only_maven_central_download_429_is_retryable(self):
        line = ("> Could not GET 'https://repo.maven.apache.org/maven2/org/jetbrains/"
                "kotlinx/coroutines.pom'. Received status code 429 from server: Too Many Requests")
        for method in ("GET", "HEAD"):
            with self.subTest(method=method), contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(ci_gradle.run_attempt([
                    sys.executable, "-c", "import sys; print(sys.argv[1]); sys.exit(1)",
                    line.replace("GET", method),
                ]), (1, True))
        for other in (line.replace("429", "404"), line.replace("429", "401"),
                      line.replace("repo.maven.apache.org", "example.test"),
                      "Test failed: expected HTTP 429", "Compilation error"):
            with self.subTest(output=other):
                self.assertIsNone(ci_gradle.MAVEN_RATE_LIMIT.search(other))

    def test_throttled_build_recovers_after_backoff(self):
        command = ["android/gradlew", "assembleDebug"]
        with patch.object(ci_gradle, "run_attempt", side_effect=[(1, True), (0, False)]) as run, \
                patch.object(ci_gradle.time, "sleep") as sleep, \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(ci_gradle.run(command), 0)
        self.assertEqual(run.call_count, 2)
        self.assertTrue(all(call.args == (command,) for call in run.call_args_list))
        sleep.assert_called_once_with(30)

    def test_persistent_throttling_stops_after_three_attempts(self):
        with patch.object(ci_gradle, "run_attempt", return_value=(9, True)) as run, \
                patch.object(ci_gradle.time, "sleep") as sleep, \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(ci_gradle.run(["gradle"]), 9)
        self.assertEqual(run.call_count, 3)
        self.assertEqual([call.args for call in sleep.call_args_list], [(30,), (60,)])

    def test_success_and_non_download_failures_do_not_retry(self):
        for result in ((0, False), (0, True), (1, False), (-15, False)):
            with self.subTest(result=result), \
                    patch.object(ci_gradle, "run_attempt", return_value=result) as run, \
                    patch.object(ci_gradle.time, "sleep") as sleep:
                self.assertEqual(ci_gradle.run(["gradle"]), result[0])
                run.assert_called_once()
                sleep.assert_not_called()

    def test_compilation_failure_after_throttling_stops_immediately(self):
        with patch.object(ci_gradle, "run_attempt", side_effect=[(1, True), (2, False)]) as run, \
                patch.object(ci_gradle.time, "sleep") as sleep, \
                contextlib.redirect_stdout(io.StringIO()):
            self.assertEqual(ci_gradle.run(["gradle"]), 2)
        self.assertEqual(run.call_count, 2)
        sleep.assert_called_once_with(30)


if __name__ == "__main__":
    unittest.main()
