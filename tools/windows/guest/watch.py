import time,pathlib,subprocess,os,signal
video=None
seen=0
try:
 for i in range(2750):
    time.sleep(1)
    status=pathlib.Path('serial.log').read_bytes()
    if len(status)>seen:
        print(status[seen:].decode('ascii','replace'),flush=True)
        seen=len(status)
    if b'RECORD' in status and video is None:
        video=subprocess.Popen(['ffmpeg','-hide_banner','-loglevel','error','-f','x11grab','-framerate','24','-video_size','1024x768','-i',os.environ['DISPLAY'],'-vf','scale=768:576:flags=neighbor','-pix_fmt','yuv420p','-c:v','libx264','-preset','veryfast','-threads','2','-crf','26','-movflags','+faststart','test.mp4'])
    if b'FINISHED' in status:break
    if i>960 and not status:break
finally:
 if video is not None:
    video.send_signal(signal.SIGINT)
    video.wait(timeout=40)
 if b'CLEARED_ALL' not in status:raise SystemExit('incomplete')
