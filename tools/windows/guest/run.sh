set -euo pipefail
src="$PWD/tools/windows/guest"
jar="$PWD/target/cilexec-app.jar"
console="$PWD/src/main/java/com/follarce/app/WindowsConsole.java"
python "$src/prepare.py"
mkdir probe
javac -proc:none -cp "$jar" -d probe "$src/Bot.java" PixelSurface.java FclExpressionEvaluator.java
jar uf "$jar" -C probe .
cp map.txt "$RUNNER_TEMP/"
cd "$RUNNER_TEMP"
mkdir media
cp "$jar" media/app.jar
cp "$src/test.ps1" media/test.ps1
cp map.txt media/
sed 's/$/\r/' "$src/probe.cmd" >media/probe.cmd
python "$src/setup.py"
curl -fLsS --retry 2 --max-time 240 'https://corretto.aws/downloads/latest/amazon-corretto-25-x64-windows-jdk.zip' -o jdk.zip
unzip -q jdk.zip -d runtime
mv runtime/* media/jdk
rm jdk.zip
genisoimage -quiet -J -joliet-long -r -o test.iso media
rm -rf media
qemu-img create -f qcow2 os.qcow2 40G
accel=tcg
cpu=max
if test -c /dev/kvm; then
  sudo setfacl -m u:"$USER":rw /dev/kvm
  accel=kvm
  cpu=host
fi
df -h .
export DISPLAY=:98
Xvfb :98 -screen 0 1024x768x24 -nolisten tcp &
sleep 2
export SDL_VIDEODRIVER=x11 SDL_AUDIODRIVER=dummy
qemu-system-x86_64 -accel "$accel" -cpu "$cpu" -m 6144 -smp 4 -nic none -display sdl -full-screen -monitor unix:"$PWD/monitor",server=on,wait=off -serial file:"$PWD/serial.log" -drive file=os.qcow2,format=qcow2,cache=writeback,index=0 -drive file=win.iso,media=cdrom,index=2 -drive file=test.iso,media=cdrom,index=3 -boot once=d > qemu.log 2>&1 &
sleep 4; cat qemu.log; python -u "$src/watch.py"
