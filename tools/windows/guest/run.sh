set -euo pipefail
src="$PWD/tools/windows/guest"
jar="$PWD/target/cilexec-app.jar"
console="$PWD/src/main/java/com/follarce/app/WindowsConsole.java"
cd "$RUNNER_TEMP"
mkdir media
cp "$jar" media/app.jar
cp "$src/test.ps1" media/test.ps1
javac -encoding UTF-8 -d media/classes "$console" "$src/ChineseProbe.java"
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
qemu-system-x86_64 -accel "$accel" -cpu "$cpu" -m 3500 -smp 2 -nic none -display none -monitor unix:"$PWD/monitor",server=on,wait=off -serial file:"$PWD/serial.log" -drive file=os.qcow2,format=qcow2,cache=writeback,index=0 -drive file=win.iso,media=cdrom,index=2 -drive file=test.iso,media=cdrom,index=3 -boot once=d -daemonize
python -u "$src/watch.py"
