#!/bin/bash
# Runs inside the Android emulator job: installs the app, makes test reels, pulls them out, takes a screenshot.
set -x
PKG=com.srisomesh.reelcut
mkdir -p emu-out
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
adb shell am instrument -w -e class $PKG.RenderTest,$PKG.FineTuneUiTest,$PKG.TimelineTest,$PKG.CaptionTest $PKG.test/androidx.test.runner.AndroidJUnitRunner | tee emu-out/instrument.txt
for f in $(adb shell run-as $PKG ls files/test-out | tr -d '\r'); do
  adb exec-out run-as $PKG cat "files/test-out/$f" > "emu-out/$f"
done
adb logcat -d > emu-out/logcat.txt
adb shell am start -n $PKG/.MainActivity
sleep 8
adb exec-out screencap -p > emu-out/home.png
# open the test project in the timeline editor (real screen capture, includes the video preview)
adb shell am force-stop $PKG
adb shell am start -n $PKG/.MainActivity --es open_project test_timeline
sleep 10
adb exec-out screencap -p > emu-out/editor.png
# Print reel details + small frame sheets into the log (readable where artifact downloads are blocked)
set +x
command -v ffmpeg >/dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq ffmpeg >/dev/null; }
echo "==REPORT"; cat emu-out/report.txt emu-out/timeline.txt
# brightness of every frame of the smooth reel (black frames show as low values)
echo "==YAVG reel_2 $(ffmpeg -v error -i emu-out/reel_2.mp4 -vf "signalstats,metadata=print:key=lavfi.signalstats.YAVG:file=-" -f null - 2>/dev/null | grep -o 'YAVG=[0-9.]*' | cut -d= -f2 | awk '{printf "%d ", $1}')"
for f in emu-out/reel_*.mp4 emu-out/timeline.mp4; do
  echo "==INFO $f"; cat "${f%.mp4}.txt" 2>/dev/null
  ffprobe -v error -show_entries stream=codec_type,codec_name,width,height,avg_frame_rate:format=duration -of compact "$f"
  echo "==CUTS $f $(ffmpeg -i "$f" -vf "select='gt(scene,0.3)',showinfo" -f null - 2>&1 | grep -o 'pts_time:[0-9.]*' | cut -d: -f2 | head -40 | tr '\n' ' ')"
  ffmpeg -v error -y -i "$f" -vf "fps=2,scale=96:-1,tile=10x3" -frames:v 1 -q:v 6 "$f.jpg"
  echo "==B64 $f $(base64 -w0 "$f.jpg")"
done
# beat sync: video cuts vs the clicks heard in reel_11 (click track), in ms (0 = cut exactly on the click)
if [ -f emu-out/reel_11.mp4 ]; then
  ffmpeg -i emu-out/reel_11.mp4 -vf "select='gt(scene,0.25)',showinfo" -an -f null - 2>&1 | grep -o 'pts_time:[0-9.]*' | cut -d: -f2 > emu-out/cuts11.txt
  ffmpeg -i emu-out/reel_11.mp4 -af silencedetect=noise=-35dB:d=0.1 -vn -f null - 2>&1 | grep -o 'silence_end: [0-9.]*' | cut -d' ' -f2 > emu-out/clicks11.txt
  python3 - <<'PY'
cuts=[float(x) for x in open('emu-out/cuts11.txt') if x.strip()]
clicks=[float(x) for x in open('emu-out/clicks11.txt') if x.strip()]
d=sorted(round((c-min(clicks,key=lambda k:abs(k-c)))*1000) for c in cuts) if clicks else []
print("==SYNC cuts=%d clicks=%d offsets_ms=%s median=%s" % (len(cuts), len(clicks), d, d[len(d)//2] if d else None))
PY
fi
# CapCut transitions up close: reel_1 from 1.5 s to 3.5 s at 15 frames a second
[ -f emu-out/reel_1.mp4 ] && ffmpeg -v error -y -ss 1.5 -t 2 -i emu-out/reel_1.mp4 -vf "fps=15,scale=100:-1,tile=6x5" -frames:v 1 -q:v 5 emu-out/tr_1.jpg && echo "==B64 tr_1 $(base64 -w0 emu-out/tr_1.jpg)"
# camera-photo reels in more detail (round circles must stay round)
for r in 9 10; do
  [ -f emu-out/reel_$r.mp4 ] && ffmpeg -v error -y -i emu-out/reel_$r.mp4 -vf "fps=2,scale=120:-1,tile=6x5" -frames:v 1 -q:v 5 emu-out/cam_$r.jpg && echo "==B64 cam_$r $(base64 -w0 emu-out/cam_$r.jpg)"
done
[ -f emu-out/setup.png ] && ffmpeg -v error -y -i emu-out/setup.png -vf "scale=360:-1" -q:v 6 emu-out/setup.jpg && echo "==B64 setup $(base64 -w0 emu-out/setup.jpg)"
[ -f emu-out/finetune.png ] && ffmpeg -v error -y -i emu-out/finetune.png -vf "scale=360:-1" -q:v 6 emu-out/finetune.jpg && echo "==B64 finetune $(base64 -w0 emu-out/finetune.jpg)"
[ -f emu-out/editor.png ] && ffmpeg -v error -y -i emu-out/editor.png -vf "scale=360:-1" -q:v 6 emu-out/editor.jpg && echo "==B64 editor $(base64 -w0 emu-out/editor.jpg)"
ffmpeg -v error -y -i emu-out/home.png -vf "scale=360:-1" -q:v 6 emu-out/home.jpg && echo "==B64 home $(base64 -w0 emu-out/home.jpg)"
# auto captions: the words heard and a frame sheet of each captioned video
cat emu-out/captions_words.txt 2>/dev/null
for f in emu-out/captions_*.mp4; do
  [ -f "$f" ] || continue
  echo "==INFO $f"; ffprobe -v error -show_entries stream=codec_type,codec_name,width,height:format=duration -of compact "$f"
  ffmpeg -v error -y -i "$f" -vf "fps=2,scale=120:-1,tile=8x2" -frames:v 1 -q:v 5 "$f.jpg" && echo "==B64 $f $(base64 -w0 "$f.jpg")"
done
grep -q "OK (5 tests)" emu-out/instrument.txt
