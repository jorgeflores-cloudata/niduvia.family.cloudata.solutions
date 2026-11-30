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
!ifndef PRODUCT_VERSION
!error "PRODUCT_VERSION is required"
!endif
!define SC_MANAGER_CONNECT_AND_CREATE 3
!define SERVICE_CHANGE_CONFIG 2
!define SERVICE_WIN32_OWN_PROCESS 16
!define SERVICE_AUTO_START 2
!define SERVICE_ERROR_NORMAL 1
!define ERROR_SERVICE_EXISTS 1073
Name "NIDUVIA ${PRODUCT_VERSION}"
Icon "${__FILEDIR__}\Niduvia.Agent\niduvia.ico"
OutFile "${OUTPUT_DIR}\Niduvia-Setup-${PRODUCT_VERSION}-win-x64.exe"
InstallDir "$PROGRAMFILES64\Cloudata\Niduvia"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
BrandingText "NIDUVIA · Un producto de Cloudata"
VIProductVersion "${PRODUCT_VERSION}.0"
VIAddVersionKey /LANG=3082 "ProductName" "NIDUVIA"
VIAddVersionKey /LANG=3082 "CompanyName" "Cloudata"
VIAddVersionKey /LANG=3082 "FileDescription" "Instalador de control parental NIDUVIA"
VIAddVersionKey /LANG=3082 "FileVersion" "${PRODUCT_VERSION}.0"
VIAddVersionKey /LANG=3082 "LegalCopyright" "Cloudata"
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "Bienvenido a NIDUVIA"
!define MUI_WELCOMEPAGE_TEXT "Instalaremos NIDUVIA ${PRODUCT_VERSION} para Windows 11.$\r$\n$\r$\nNecesitarás una cuenta Windows estándar para tu hijo y el código de vinculación de tu panel familiar.$\r$\n$\r$\nEl instalador requiere permisos de administrador. Los controles comenzarán después de vincular el equipo."
!insertmacro MUI_PAGE_WELCOME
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
  ; Keep the LocalSystem executable under the protected Program Files directory.
  StrCpy $INSTDIR "$PROGRAMFILES64\Cloudata\Niduvia"
FunctionEnd

Function RegisterNiduviaService
  ; Pass the quoted executable and its argument directly to the SCM. A nested
  ; command line for sc.exe split the Program Files path into two arguments.
  StrCpy $4 '$\"$INSTDIR\Niduvia.exe$\" --service'
  System::Call "advapi32::OpenSCManagerW(p 0, p 0, i ${SC_MANAGER_CONNECT_AND_CREATE}) p.r2 ?e"
  Pop $0
  ${If} $2 != 0
    System::Call 'advapi32::CreateServiceW(p r2, w "Niduvia", w "NIDUVIA - Protección familiar", i ${SERVICE_CHANGE_CONFIG}, i ${SERVICE_WIN32_OWN_PROCESS}, i ${SERVICE_AUTO_START}, i ${SERVICE_ERROR_NORMAL}, w r4, p 0, p 0, p 0, p 0, p 0) p.r3 ?e'
    Pop $0
    ${If} $3 != 0
      StrCpy $0 0
      System::Call "advapi32::CloseServiceHandle(p r3)"
    ${ElseIf} $0 == ${ERROR_SERVICE_EXISTS}
      System::Call 'advapi32::OpenServiceW(p r2, w "Niduvia", i ${SERVICE_CHANGE_CONFIG}) p.r3 ?e'
      Pop $0
      ${If} $3 != 0
        System::Call 'advapi32::ChangeServiceConfigW(p r3, i ${SERVICE_WIN32_OWN_PROCESS}, i ${SERVICE_AUTO_START}, i ${SERVICE_ERROR_NORMAL}, w r4, p 0, p 0, p 0, p 0, p 0, w "NIDUVIA - Protección familiar") i.r5 ?e'
        Pop $0
        ${If} $5 != 0
          StrCpy $0 0
        ${EndIf}
        System::Call "advapi32::CloseServiceHandle(p r3)"
      ${EndIf}
    ${EndIf}
    System::Call "advapi32::CloseServiceHandle(p r2)"
  ${EndIf}
  ${If} $0 != 0
    SetErrorLevel $0
    MessageBox MB_ICONSTOP "No se pudo registrar el servicio NIDUVIA. Código de Windows: $0" /SD IDOK
    Abort
  ${EndIf}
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
  Call RegisterNiduviaService
  nsExec::ExecToLog '"$SYSDIR\sc.exe" description Niduvia "Aplica las reglas familiares solo a la cuenta Windows vinculada."'
  nsExec::ExecToLog '"$SYSDIR\sc.exe" failure Niduvia reset= 86400 actions= restart/5000/restart/15000/restart/30000'
  nsExec::ExecToStack '"$SYSDIR\sc.exe" start Niduvia'
  Pop $0
  Pop $1
  ${If} $0 != 0
  ${AndIf} $0 != 1056
    SetErrorLevel 1
    MessageBox MB_ICONSTOP "Se instalaron los archivos, pero el servicio no inició. Código: $0. Revisa Servicios de Windows antes de vincular." /SD IDOK
    Abort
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
