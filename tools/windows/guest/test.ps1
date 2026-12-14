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
try {
 Mark ("focus="+([Probe]::GetForegroundWindow() -eq [Probe]::GetConsoleWindow()))
 $p=Start-Process java.exe -ArgumentList '--enable-native-access=ALL-UNNAMED','-jar','app.jar' -NoNewWindow -PassThru
 AwaitText 'characters)>'
 Mark ("mode="+[Probe]::Mode())
 $pw=[guid]::NewGuid().ToString('N').Substring(0,12)
 [Probe]::Send($pw)
 Start-Sleep -Milliseconds 600
 if([Probe]::Screen().Contains($pw) -or ([Probe]::Mode() -band 4)){throw 'password visible'}
 Mark 'password hidden'
 EnterLine ''
 AwaitText 'Confirm password>'
 EnterLine $pw
 AwaitText 'access>'
 EnterLine 'login'
 AwaitText 'username>'
 EnterLine 'local'
 EnterLine $pw
 AwaitText 'authenticated as local'
 AwaitText 'FCL terminal'
 EnterLine '12345+54321'
 AwaitText '66666'
 $zh=([string][char]0x4e2d)+[char]0x6587+[char]0x6d4b+[char]0x8bd5
 EnterLine ('"'+$zh+'"')
 AwaitText $zh
 Start-Sleep -Seconds 2
 Mark 'JAR_OK'
} catch {
 Mark ("FAIL "+$_.Exception.Message)
 Write-Host $_
 $port.Close()
 exit 1
}
$port.Close()
exit 0
