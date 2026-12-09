English test question: question-en.wav, 16 kHz mono PCM16.
Generated with FFmpeg flite, CMU US slt voice, saying: What part is this?
Command: ffmpeg -f lavfi -i "flite=text='What part is this?':voice=slt" -ar 16000 -ac 1 question-en.wav
The retained question-ru.wav is a historical fixture and is not used by English-default tests.

attachment-test.webm: one second of synthetic red frames, 64x48, 5 fps, VP9, no audio.
Used to check imported video recovery and actual WebM MIME metadata, including when
the selected filename has an MP4 extension. Contains no workshop or personal media.
Command: ffmpeg -f lavfi -i color=c=red:s=64x48:r=5 -t 1 -an -c:v libvpx-vp9 attachment-test.webm
