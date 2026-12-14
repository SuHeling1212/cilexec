import socket,time,base64,subprocess,pathlib
sock=socket.socket(socket.AF_UNIX)
sock.connect('monitor')
def screen():
    sock.sendall(('screendump '+str(pathlib.Path('view.ppm').absolute())+'\n').encode())
    time.sleep(2)
    data=subprocess.check_output(['convert','view.ppm','-resize','1024x768>','-quality','88','jpg:-'])
    b=base64.b64encode(data).decode()
    for i in range(0,len(b),4000): print('SCREEN '+b[i:i+4000])
    print('ENDSCREEN')
sent=False
for i in range(720):
    time.sleep(1)
    status=pathlib.Path('serial.log').read_bytes()
    if b'KEY_WAIT' in status and not sent:
        sent=True
        time.sleep(4)
        sock.sendall(b'sendkey 7\n')
    if i%45==0:
        print('Elapsed',i+1,'seconds',status[-80:],flush=True)
    if b'PROBE_' in status:
        print(status[-900:])
        screen()
        sock.sendall(b'quit\n')
        if b"JAR_OK" not in status or b'KEY_OK' not in status: raise SystemExit(1)
        break
else:
    screen()
    raise SystemExit('Timeout')
