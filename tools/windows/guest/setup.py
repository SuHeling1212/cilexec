import secrets
import xml.etree.ElementTree as ET
from pathlib import Path

pw = secrets.token_hex(14)+'Ab1!'
def component(name,body):
    return f'<component name="Microsoft-Windows-{name}" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">{body}</component>'
locale='<InputLocale>0804:00000804</InputLocale><SystemLocale>zh-CN</SystemLocale><UILanguage>zh-CN</UILanguage><UserLocale>zh-CN</UserLocale>'
xml = '<unattend xmlns="urn:schemas-microsoft-com:unattend" xmlns:wcm="http://schemas.microsoft.com/WMIConfig/2002/State"><settings pass="windowsPE">'
xml+=component('International-Core-WinPE','<SetupUILanguage><UILanguage>zh-CN</UILanguage></SetupUILanguage>'+locale)
xml+=component('Setup','''<DiskConfiguration><Disk wcm:action="add"><DiskID>0</DiskID><WillWipeDisk>true</WillWipeDisk>
<CreatePartitions><CreatePartition wcm:action="add"><Order>1</Order><Type>Primary</Type><Extend>true</Extend></CreatePartition></CreatePartitions>
<ModifyPartitions><ModifyPartition wcm:action="add"><Order>1</Order><PartitionID>1</PartitionID><Active>true</Active><Format>NTFS</Format><Label>System</Label></ModifyPartition></ModifyPartitions>
</Disk></DiskConfiguration>
<ImageInstall><OSImage><InstallFrom><MetaData wcm:action="add"><Key>/IMAGE/INDEX</Key><Value>1</Value></MetaData></InstallFrom><InstallTo><DiskID>0</DiskID><PartitionID>1</PartitionID></InstallTo></OSImage></ImageInstall>
<UserData><AcceptEula>true</AcceptEula><FullName>Test</FullName><Organization>Test</Organization></UserData>''')
xml+='</settings><settings pass="oobeSystem">'+component('International-Core',locale)
password=f'<Password><Value>{pw}</Value><PlainText>true</PlainText></Password>'
xml+=component('Shell-Setup',f'''<OOBE><HideEULAPage>true</HideEULAPage><HideOnlineAccountScreens>true</HideOnlineAccountScreens><HideWirelessSetupInOOBE>true</HideWirelessSetupInOOBE><ProtectYourPC>3</ProtectYourPC></OOBE>
<UserAccounts><LocalAccounts><LocalAccount wcm:action="add"><Name>Tester</Name><Group>Administrators</Group>{password}</LocalAccount></LocalAccounts></UserAccounts>
<AutoLogon><Username>Tester</Username><Enabled>true</Enabled><LogonCount>1</LogonCount>{password}</AutoLogon>
<FirstLogonCommands><SynchronousCommand wcm:action="add"><Order>1</Order><CommandLine>cmd.exe /c for %d in (D E F G H) do if exist %d:\\probe.cmd call %d:\\probe.cmd</CommandLine></SynchronousCommand></FirstLogonCommands>''')
xml+='</settings></unattend>'
ET.fromstring(xml)
Path('media/Autounattend.xml').write_text(xml)
