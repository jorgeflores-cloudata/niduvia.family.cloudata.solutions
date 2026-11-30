Unicode true
!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "x64.nsh"
!ifndef APP_SOURCE
!error "APP_SOURCE must point to dotnet publish output"
!endif
!ifndef OUTPUT_DIR
!error "OUTPUT_DIR is required"
!endif
!define PRODUCT_VERSION "1.0.0"
Name "NIDUVIA ${PRODUCT_VERSION}"
Icon "${__FILEDIR__}\Niduvia.Agent\niduvia.ico"
OutFile "${OUTPUT_DIR}\Niduvia-Setup-1.0.0-win-x64.exe"
InstallDir "$PROGRAMFILES64\Cloudata\Niduvia"
InstallDirRegKey HKLM "Software\Cloudata\Niduvia" "InstallDir"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
BrandingText "NIDUVIA · Un producto de Cloudata"
VIProductVersion "1.0.0.0"
VIAddVersionKey /LANG=3082 "ProductName" "NIDUVIA"
VIAddVersionKey /LANG=3082 "CompanyName" "Cloudata"
VIAddVersionKey /LANG=3082 "FileDescription" "Instalador de control parental NIDUVIA"
VIAddVersionKey /LANG=3082 "FileVersion" "1.0.0.0"
VIAddVersionKey /LANG=3082 "LegalCopyright" "Cloudata"
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "Bienvenido a NIDUVIA"
!define MUI_WELCOMEPAGE_TEXT "Instalaremos NIDUVIA 1.0.0 para Windows 11.$\r$\n$\r$\nNecesitarás una cuenta Windows estándar para tu hijo y el código de vinculación de tu panel familiar.$\r$\n$\r$\nEl instalador requiere permisos de administrador. Los controles comenzarán después de vincular el equipo."
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_RUN "$INSTDIR\Niduvia.exe"
!define MUI_FINISHPAGE_RUN_PARAMETERS "--configure"
!define MUI_FINISHPAGE_RUN_TEXT "Abrir el asistente de vinculación"
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Spanish"

Function .onInit
  ${IfNot} ${RunningX64}
    MessageBox MB_ICONSTOP "Esta edición de NIDUVIA requiere Windows de 64 bits."
    Abort
  ${EndIf}
  SetRegView 64
FunctionEnd

Section "NIDUVIA" SEC_MAIN
  SetRegView 64
  SetShellVarContext all
  nsExec::ExecToLog '"$SYSDIR\sc.exe" stop Niduvia'
  IfFileExists "$INSTDIR\Niduvia.exe" 0 +2
    ExecWait '"$INSTDIR\Niduvia.exe" --close-ui'
  Sleep 2000
  SetOutPath "$INSTDIR"
  File /r "${APP_SOURCE}\*.*"
  nsExec::ExecToStack '"$SYSDIR\sc.exe" create Niduvia binPath= "$\"$INSTDIR\Niduvia.exe$\" --service" start= auto DisplayName= "NIDUVIA - Protección familiar"'
  Pop $0
  Pop $1
  ${If} $0 != 0
  ${AndIf} $0 != 1073
    MessageBox MB_ICONSTOP "No se pudo registrar el servicio NIDUVIA. Código: $0"
    Abort
  ${EndIf}
  nsExec::ExecToLog '"$SYSDIR\sc.exe" config Niduvia binPath= "$\"$INSTDIR\Niduvia.exe$\" --service" start= auto'
  nsExec::ExecToLog '"$SYSDIR\sc.exe" description Niduvia "Aplica las reglas familiares solo a la cuenta Windows vinculada."'
  nsExec::ExecToLog '"$SYSDIR\sc.exe" failure Niduvia reset= 86400 actions= restart/5000/restart/15000/restart/30000'
  nsExec::ExecToStack '"$SYSDIR\sc.exe" start Niduvia'
  Pop $0
  Pop $1
  ${If} $0 != 0
  ${AndIf} $0 != 1056
    MessageBox MB_ICONSTOP "Se instalaron los archivos, pero el servicio no inició. Código: $0. Revisa Servicios de Windows antes de vincular."
  ${EndIf}
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  CreateDirectory "$SMPROGRAMS\NIDUVIA"
  CreateShortcut "$SMPROGRAMS\NIDUVIA\Configurar NIDUVIA.lnk" "$INSTDIR\Niduvia.exe" "--configure"
  WriteRegStr HKLM "Software\Cloudata\Niduvia" "InstallDir" "$INSTDIR"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "DisplayName" "NIDUVIA"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "DisplayVersion" "${PRODUCT_VERSION}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "Publisher" "Cloudata"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "DisplayIcon" "$INSTDIR\Niduvia.exe"
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "NoModify" 1
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "NoRepair" 1
SectionEnd

Section "Uninstall"
  SetRegView 64
  SetShellVarContext all
  nsExec::ExecToLog '"$SYSDIR\sc.exe" stop Niduvia'
  Sleep 2000
  ExecWait '"$INSTDIR\Niduvia.exe" --cleanup'
  nsExec::ExecToLog '"$SYSDIR\sc.exe" delete Niduvia'
  Delete "$SMPROGRAMS\NIDUVIA\Configurar NIDUVIA.lnk"
  RMDir "$SMPROGRAMS\NIDUVIA"
  DeleteRegKey HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia"
  DeleteRegKey HKLM "Software\Cloudata\Niduvia"
  Delete /REBOOTOK "$INSTDIR\*.*"
  RMDir /REBOOTOK "$INSTDIR"
SectionEnd
