#!/bin/bash
# Usage: run_tests.sh path/to/dn_cli   (needs ffmpeg with libmp3lame)
CLI=$(realpath "$1"); T=$(mktemp -d); cd "$T"; fail=0
ff() { ffmpeg -v error -y "$@"; }
# music-like: chord + noise bursts with strong transients
M="aevalsrc='0.25*sin(220*2*PI*t)*(0.6+0.4*sin(2*PI*t*0.3))+0.2*sin(331*2*PI*t)+0.5*exp(-30*mod(t,0.5))*sin(60*2*PI*t)+0.3*exp(-60*mod(t,0.25))*(random(0)-0.5)|0.2*sin(277*2*PI*t)+0.2*sin(441*2*PI*t)+0.5*exp(-30*mod(t,0.5))*sin(60*2*PI*t)+0.3*exp(-60*mod(t,0.25))*(random(1)-0.5)':d=20"
ff -f lavfi -i "$M:s=44100" -af volume=-15dB -metadata title='Titlu șțăîâ' -metadata artist=X -metadata replaygain_track_gain='-6.00 dB' -b:a 192k quiet_cbr192.mp3
ff -f lavfi -i "$M:s=44100" -af volume=6dB -b:a 320k loud_320.mp3
ff -f lavfi -i "$M:s=48000" -af volume=-20dB -q:a 2 vbr48.mp3
ff -f lavfi -i "$M:s=44100" -ac 1 -b:a 96k mono96.mp3
ff -f lavfi -i "$M:s=22050" -af volume=-10dB -b:a 64k mpeg2_22k.mp3
ff -f lavfi -i "$M:s=8000" -ac 1 -b:a 16k mpeg25_8k.mp3
ff -f lavfi -i "$M:s=44100" -id3v2_version 3 -write_id3v1 1 -metadata title=Old -b:a 128k -write_xing 0 noxing_v1.mp3
# strong transients over a quiet bed: needs the limiter
P="aevalsrc='0.03*sin(300*2*PI*t)+0.03*sin(1210*2*PI*t)+0.8*exp(-80*mod(t,0.5))*sin(90*2*PI*t)|0.03*sin(400*2*PI*t)+0.8*exp(-80*mod(t,0.5))*sin(90*2*PI*t)':d=20:s=44100"
ff -f lavfi -i "$P" -b:a 256k peaky.mp3
ff -f lavfi -i "$P" -ac 1 -b:a 128k peaky_mono.mp3
ff -f lavfi -i "sine=1000:d=3,volume=-30dB" -b:a 128k sine_quiet.mp3
ff -f lavfi -i "testsrc=s=300x300:d=1" -frames:v 1 c.png
ff -i quiet_cbr192.mp3 -i c.png -map 0:a -map 1 -c:a copy -disposition:v attached_pic cover.mp3
for f in *.mp3; do case $f in out_*) continue;; esac
  mono=$(ffprobe -v error -select_streams a -show_entries stream=channels -of csv=p=0 "$f")
  r=$("$CLI" "$f" "out_$f" -14); st=$?
  m=$(ffmpeg -nostats -i "out_$f" -map 0:a -af "ebur128=peak=true:framelog=quiet$([ "$mono" = 1 ] && echo :dualmono=true)" -f null - 2>&1 | awk '/ I:/{i=$2}/Peak:/{p=$2}END{print i, p}')
  d() { ffmpeg -v error -i "$1" -map 0:a -f s16le - | wc -c; }
  a=$(d "$f"); b=$(d "out_$f"); w=ok
  awk -v m="$m" 'BEGIN{split(m,x," "); exit !(x[1]>-14.6 && x[1]<-13.4 && x[2]<0.5)}' || w=FAIL
  [ $st = 0 ] || w=FAIL
  [ "$w" = ok ] || fail=1
  printf '%-18s %s | ffmpeg: %s | bytes %s->%s %s\n   %s\n' "$f" "$w" "$m" $a $b "$(ffprobe -v error -select_streams a -show_entries stream=bit_rate -of csv=p=0 "$f" "$f" 2>/dev/null)/$(ffprobe -v error -select_streams a -show_entries stream=bit_rate -of csv=p=0 "out_$f")" "$r"
done
# second run must leave the file alone
"$CLI" out_cover.mp3 again.mp3 | grep -q rc=1 && echo "second run skips: ok" || { echo "second run: FAIL"; fail=1; }
echo "--- tags"; ffprobe -v error -show_entries format_tags:stream=codec_name -of compact out_cover.mp3; ffprobe -v error -show_entries format_tags -of compact out_noxing_v1.mp3
ffprobe -v error -show_entries format_tags out_quiet_cbr192.mp3 | grep -qi replaygain && { echo "stale replaygain: FAIL"; fail=1; }
# broken input must not produce output
head -c 5000 /dev/urandom > junk.mp3; : > empty.mp3; ff -f lavfi -i anullsrc=d=3 -b:a 128k silent.mp3
for f in junk empty silent; do echo "$f: $("$CLI" $f.mp3 o_$f.mp3)"; [ -e o_$f.mp3 ] && { echo FAIL; fail=1; }; done
rm -rf "$T"; [ $fail = 0 ] && echo ALL OK || echo FAILED; exit $fail
