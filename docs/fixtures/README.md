# Live backend fixtures

`red-panel.jpg` is a generated 640×480 JPEG: a red panel on a white background. The Russian question is synthesized speech in [question-ru.wav](../../android/app/src/androidTest/assets/question-ru.wav), mono PCM16 at 16 kHz, approximately 2.5 seconds: «Боб, смотри, что это за деталь?».

With the backend running and `GARAGEAID_BEARER_TOKEN` exported:

```sh
scripts/smoke-backend.py android/app/src/androidTest/assets/question-ru.wav docs/fixtures/red-panel.jpg --width 640 --height 480 --url http://<linux-tailscale-ip>:18787
```

This is a live, paid OpenAI transcription and Codex vision request. It asserts Cyrillic text and matching request IDs. It does not test the phone microphone.
