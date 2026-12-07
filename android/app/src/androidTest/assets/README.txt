English test question: question-en.wav, 16 kHz mono PCM16.
Generated with FFmpeg flite, CMU US slt voice, saying: What part is this?
Command: ffmpeg -f lavfi -i "flite=text='What part is this?':voice=slt" -ar 16000 -ac 1 question-en.wav
The retained question-ru.wav is a historical fixture and is not used by English-default tests.
