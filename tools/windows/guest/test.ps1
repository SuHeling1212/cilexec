$ErrorActionPreference='Stop'
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Text;
public class Probe {
 [DllImport("kernel32")] public static extern IntPtr GetConsoleWindow();
 [DllImport("user32")] public static extern IntPtr GetForegroundWindow();
 [DllImport("kernel32")] static extern IntPtr GetStdHandle(int n);
 [DllImport("kernel32")] static extern bool GetConsoleMode(IntPtr h,out int m);
 [DllImport("kernel32")] static extern bool GetConsoleScreenBufferInfo(IntPtr h, [Out] short[] s);
 [DllImport("kernel32",CharSet=CharSet.Unicode)] static extern bool ReadConsoleOutputCharacterW(IntPtr h,StringBuilder s,int len,int pos,out int n);
 [DllImport("kernel32",CharSet=CharSet.Unicode)] static extern bool WriteConsoleInputW(IntPtr h,byte[] a,int size,out int n);
 public static int Mode(){int m; GetConsoleMode(GetStdHandle(-10),out m);return m;}
 public static string Screen(){
  IntPtr h=GetStdHandle(-11);short[] a=new short[11];
  if(!GetConsoleScreenBufferInfo(h,a))throw new Exception("no console");
  int start=Math.Max(0,a[3]-22);
  int len=(a[3]-start+1)*a[0],n;
  StringBuilder b=new StringBuilder(len+1);
  if(!ReadConsoleOutputCharacterW(h,b,len,start<<16,out n))throw new Exception("screen read");
  return b.ToString();
 }
 public static void Send(string s){
  foreach(char c in s){
   byte[] a=new byte[40];int n;
   for(int j=0;j<40;j+=20){
    a[j]=1;a[j+4]=(byte)(j==0?1:0);a[j+8]=1;
    a[j+10]=(byte)(c==13?13:231);a[j+14]=(byte)c;a[j+15]=(byte)(c>>8);
   }
   if(!WriteConsoleInputW(GetStdHandle(-10),a,2,out n)||n!=2)throw new Exception("key delivery");
   System.Threading.Thread.Sleep(45);
  }
 }
}
'@
$port=[System.IO.Ports.SerialPort]::new("COM1",9600)
$port.Open()
function Mark([string]$s){ $port.WriteLine($s) }
function AwaitText([string]$s){
 for($i=0;$i -lt 300;$i++){
  if([Probe]::Screen().Contains($s)){Mark "seen $s";return}
  Start-Sleep -Milliseconds 200
 }
 throw "missing $s"
}
function EnterLine([string]$s){ [Probe]::Send($s+"`r"); Start-Sleep -Milliseconds 500 }
function Disk([string]$commands){
 $commands | Set-Content -Encoding Ascii commands.txt
 diskpart /s commands.txt | Out-Host
 if($LASTEXITCODE -ne 0){throw 'diskpart failed'}
}
function RunGame([bool]$first){
 Clear-Host
 Write-Host 'CilExec   /   Windows 10   /   NTFS removable volume R:'
 $script:p=Start-Process java.exe -ArgumentList '--enable-native-access=ALL-UNNAMED','-Dcilexec.data=R:\cilexec-data','-jar','app.jar' -NoNewWindow -PassThru
 if($first){
  AwaitText 'characters)>'
  EnterLine $pw
  AwaitText 'Confirm password>'
  EnterLine $pw
 }
 AwaitText 'access>'
 EnterLine 'login'
 AwaitText 'username>'
 EnterLine 'local'
 EnterLine $pw
 AwaitText 'authenticated as local'
 AwaitText 'FCL terminal'
 if($first){
  EnterLine 'import "6513f84dbb96660ce03fdd806671fc51f1a50bf2d079ae8f0e0f03f397c5e5e1" as "doom"'
  Start-Sleep -Seconds 2
  EnterLine 'doom.play()'
 }
}
function WaitForFile([string]$name,[int]$limit){
 for($i=0;$i -lt $limit*2;$i++){
  if(Test-Path $name){return}
  if($p.HasExited -or (Test-Path 'dead')){throw "early exit $name"}
  if(($i % 20) -eq 0 -and (Test-Path bot.log)){Mark (Get-Content bot.log -Tail 1)}
  Start-Sleep -Milliseconds 500
 }
 throw "timeout $name"
}
try {
 Set-Location $env:TEMP
 $pw=[guid]::NewGuid().ToString('N').Substring(0,12)
 $path=Join-Path $env:TEMP 'CilTest.vhdx'
 if((Test-Path R:\) -or (Test-Path $path)){throw 'occupied'}
 $select="select vdisk file=`"$path`"`r`n"
 Disk ("create vdisk file=`"$path`" maximum=2048 type=expandable`r`n"+$select+"attach vdisk`r`ncreate partition primary`r`nformat fs=ntfs quick label=CILTEST`r`nassign letter=R")
 Set-Content R:\identity.txt 'E1M1'
 Start-Sleep -Seconds 80
 Mark 'RECORD'
 Start-Sleep -Seconds 3
 RunGame $true
 WaitForFile 'pull' 360
 Mark ("PULL "+(Get-Content bot.log -Tail 1))
 Disk ($select+'detach vdisk')
 if(Test-Path R:\){throw 'drive still present'}
 Mark 'DETACHED'
 Start-Sleep -Seconds 5
 if(!$p.HasExited){taskkill /PID $p.Id /T /F | Out-Host}
 Get-Process postgres -ErrorAction SilentlyContinue | Where-Object {$_.Path -like "$env:TEMP\cilexec-data\bin\*"} | Stop-Process -Force -ErrorAction SilentlyContinue
 Start-Sleep -Seconds 2
 Write-Host 'R: OFFLINE   /   Game interrupted'
 Start-Sleep -Seconds 2
 Disk ($select+'attach vdisk')
 Start-Sleep -Seconds 2
 if((Get-Content R:\identity.txt) -ne 'E1M1'){throw 'wrong drive'}
 Mark 'REMOUNTED'
 Set-Content second 'resume'
 RunGame $false
 WaitForFile 'done' 1320
 Mark (Get-Content done -Raw)
 if(!(Select-String 'KILLS 31;' done)){throw 'incomplete'}
 Mark 'CLEARED_ALL'
 Start-Sleep -Seconds 6
} catch {
 Mark ("FAIL "+$_.Exception.Message)
 Write-Host $_
 Start-Sleep -Seconds 5
} finally {
 if(Test-Path bot.log){Mark (Get-Content bot.log -Tail 1)}
 if(Test-Path frames.log){
  $times=@(Get-Content frames.log | ForEach-Object {[long]($_.Split(' ')[0])})
  $gaps=@(for($j=1;$j -lt $times.Count;$j++){ $times[$j]-$times[$j-1] })
  $sorted=@($gaps|Sort-Object)
  Mark ("frames="+$times.Count+" p95="+$sorted[[int]($sorted.Count*0.95)]+" max="+$sorted[-1]+" over250="+@($gaps|Where-Object {$_ -gt 250}).Count)
 }
 Mark 'FINISHED'
 $port.Close()
}
