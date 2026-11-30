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
!define SC_MANAGER_CONNECT 1
!define SERVICE_CHANGE_CONFIG 2
!define SERVICE_QUERY_AND_STOP 36
!define SERVICE_WIN32_OWN_PROCESS 16
!define SERVICE_AUTO_START 2
!define SERVICE_ERROR_NORMAL 1
!define SERVICE_CONTROL_STOP 1
!define SERVICE_STOPPED 1
!define SERVICE_STOP_PENDING 3
!define ERROR_SERVICE_CANNOT_ACCEPT_CTRL 1061
!define ERROR_SERVICE_NOT_ACTIVE 1062
!define ERROR_SERVICE_DOES_NOT_EXIST 1060
!define ERROR_SERVICE_MARKED_FOR_DELETE 1072
!define ERROR_SERVICE_EXISTS 1073
!define ERROR_TIMEOUT 1460
!define APP_NAME "Faro de Cloudata"
Var WelcomeTitle
Var WelcomeText
Var WelcomeAction
Name "${APP_NAME} ${PRODUCT_VERSION}"
OutFile "${OUTPUT_DIR}\Niduvia-Setup-${PRODUCT_VERSION}-win-x64.exe"
InstallDir "$PROGRAMFILES64\Cloudata\Niduvia"
RequestExecutionLevel admin
SetCompressor /SOLID lzma
BrandingText "FARO · Cloudata"
VIProductVersion "${PRODUCT_VERSION}.0"
VIAddVersionKey /LANG=3082 "ProductName" "${APP_NAME}"
VIAddVersionKey /LANG=3082 "CompanyName" "Cloudata"
VIAddVersionKey /LANG=3082 "FileDescription" "Instalador de ${APP_NAME}"
VIAddVersionKey /LANG=3082 "FileVersion" "${PRODUCT_VERSION}.0"
VIAddVersionKey /LANG=3082 "LegalCopyright" "Cloudata"
!define MUI_ABORTWARNING
!define MUI_ICON "${__FILEDIR__}\Niduvia.Agent\niduvia.ico"
!define MUI_UNICON "${__FILEDIR__}\Niduvia.Agent\niduvia.ico"
!define MUI_HEADERIMAGE
!define MUI_HEADERIMAGE_RIGHT
!define MUI_HEADERIMAGE_BITMAP "${__FILEDIR__}\installer-header.bmp"
!define MUI_WELCOMEPAGE_TITLE "$WelcomeTitle"
!define MUI_WELCOMEPAGE_TEXT "$WelcomeText"
!define MUI_PAGE_CUSTOMFUNCTION_SHOW ShowWelcomeAction
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_RUN "$INSTDIR\Niduvia.exe"
!define MUI_FINISHPAGE_RUN_PARAMETERS "--configure"
!define MUI_FINISHPAGE_RUN_TEXT "Abrir ${APP_NAME}"
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Spanish"

Function .onInit
  ${IfNot} ${RunningX64}
    MessageBox MB_ICONSTOP "Esta edición de ${APP_NAME} requiere Windows de 64 bits."
    Abort
  ${EndIf}
  SetRegView 64
  ; Keep the LocalSystem executable under the protected Program Files directory.
  StrCpy $INSTDIR "$PROGRAMFILES64\Cloudata\Niduvia"
  StrCpy $WelcomeTitle "Instalar ${APP_NAME}"
  StrCpy $WelcomeAction "Instalar"
  StrCpy $WelcomeText "Instalaremos ${APP_NAME} ${PRODUCT_VERSION} para Windows 11.$\r$\n$\r$\nElige la cuenta Windows de tu hijo, estándar o administradora, y genera un código de vinculación en el panel familiar.$\r$\n$\r$\nLos controles comenzarán después de vincular el equipo."
  ${If} ${FileExists} "$INSTDIR\Niduvia.exe"
    ReadRegStr $0 HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "DisplayVersion"
    ${If} $0 == "${PRODUCT_VERSION}"
      StrCpy $WelcomeTitle "Reparar ${APP_NAME}"
      StrCpy $WelcomeAction "Reparar"
      StrCpy $WelcomeText "Repararemos los archivos de ${APP_NAME} ${PRODUCT_VERSION}. Conservaremos el vínculo y la configuración del equipo."
    ${Else}
      StrCpy $WelcomeTitle "Actualizar a ${APP_NAME}"
      StrCpy $WelcomeAction "Actualizar"
      StrCpy $WelcomeText "Instalaremos ${APP_NAME} ${PRODUCT_VERSION} sobre la instalación existente. Conservaremos el vínculo y la configuración del equipo."
    ${EndIf}
  ${EndIf}
FunctionEnd

Function ShowWelcomeAction
  GetDlgItem $0 $HWNDPARENT 1
  SendMessage $0 ${WM_SETTEXT} 0 "STR:$WelcomeAction"
FunctionEnd

!macro DefineStopNiduviaService Prefix
Function ${Prefix}StopNiduviaService
  StrCpy $8 0
  System::Call "advapi32::OpenSCManagerW(p 0, p 0, i ${SC_MANAGER_CONNECT}) p.r2 ?e"
  Pop $0
  ${If} $2 != 0
    System::Call 'advapi32::OpenServiceW(p r2, w "Niduvia", i ${SERVICE_QUERY_AND_STOP}) p.r3 ?e'
    Pop $0
    System::Call "advapi32::CloseServiceHandle(p r2)"
    ${If} $3 != 0
      ; SERVICE_STATUS consists of seven DWORDs. Read its second member for the state.
      System::Alloc 28
      Pop $4
      StrCpy $7 0
      ${Do}
        System::Call 'advapi32::QueryServiceStatus(p r3, p r4) i.r5 ?e'
        Pop $0
        ${If} $5 == 0
          ${ExitDo}
        ${EndIf}
        System::Call '*$4(i .r5, i .r6)'
        ${If} $6 == ${SERVICE_STOPPED}
          StrCpy $0 0
          ${ExitDo}
        ${EndIf}
        StrCpy $8 1
        ${If} $6 != ${SERVICE_STOP_PENDING}
          System::Call 'advapi32::ControlService(p r3, i ${SERVICE_CONTROL_STOP}, p r4) i.r5 ?e'
          Pop $0
          ${If} $5 == 0
          ${AndIf} $0 != ${ERROR_SERVICE_CANNOT_ACCEPT_CTRL}
          ${AndIf} $0 != ${ERROR_SERVICE_NOT_ACTIVE}
            ${ExitDo}
          ${EndIf}
        ${EndIf}
        Sleep 250
        IntOp $7 $7 + 1
        StrCpy $0 ${ERROR_TIMEOUT}
      ${LoopWhile} $7 < 120
      System::Free $4
      System::Call "advapi32::CloseServiceHandle(p r3)"
    ${ElseIf} $0 == ${ERROR_SERVICE_DOES_NOT_EXIST}
      StrCpy $0 0
    ${EndIf}
  ${EndIf}
  ${If} $0 != 0
    SetErrorLevel $0
    MessageBox MB_ICONSTOP "No se pudo detener el servicio de ${APP_NAME}. Código de Windows: $0" /SD IDOK
    Abort
  ${EndIf}
FunctionEnd
!macroend
!insertmacro DefineStopNiduviaService ""
!insertmacro DefineStopNiduviaService "un."

Function RegisterNiduviaService
  ; Pass the quoted executable and its argument directly to the SCM. A nested
  ; command line for sc.exe split the Program Files path into two arguments.
  StrCpy $4 '$\"$INSTDIR\Niduvia.exe$\" --service'
  System::Call "advapi32::OpenSCManagerW(p 0, p 0, i ${SC_MANAGER_CONNECT_AND_CREATE}) p.r2 ?e"
  Pop $0
  ${If} $2 != 0
    System::Call 'advapi32::CreateServiceW(p r2, w "Niduvia", w "${APP_NAME} - Protección familiar", i ${SERVICE_CHANGE_CONFIG}, i ${SERVICE_WIN32_OWN_PROCESS}, i ${SERVICE_AUTO_START}, i ${SERVICE_ERROR_NORMAL}, w r4, p 0, p 0, p 0, p 0, p 0) p.r3 ?e'
    Pop $0
    ${If} $3 != 0
      StrCpy $0 0
      System::Call "advapi32::CloseServiceHandle(p r3)"
    ${ElseIf} $0 == ${ERROR_SERVICE_EXISTS}
      System::Call 'advapi32::OpenServiceW(p r2, w "Niduvia", i ${SERVICE_CHANGE_CONFIG}) p.r3 ?e'
      Pop $0
      ${If} $3 != 0
        System::Call 'advapi32::ChangeServiceConfigW(p r3, i ${SERVICE_WIN32_OWN_PROCESS}, i ${SERVICE_AUTO_START}, i ${SERVICE_ERROR_NORMAL}, w r4, p 0, p 0, p 0, p 0, p 0, w "${APP_NAME} - Protección familiar") i.r5 ?e'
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
    MessageBox MB_ICONSTOP "No se pudo registrar el servicio de ${APP_NAME}. Código de Windows: $0" /SD IDOK
    Abort
  ${EndIf}
FunctionEnd

Section "${APP_NAME}" SEC_MAIN
  SetRegView 64
  SetShellVarContext all
  Call StopNiduviaService
  ${If} ${FileExists} "$INSTDIR\Niduvia.exe"
    StrCpy $0 1
    ExecWait '"$INSTDIR\Niduvia.exe" --close-ui' $0
    ${If} $0 != 0
      ${If} $8 == 1
        nsExec::ExecToLog '"$SYSDIR\sc.exe" start Niduvia'
      ${EndIf}
      SetErrorLevel 1
      MessageBox MB_ICONSTOP "No se pudieron cerrar las ventanas del aplicativo. Ciérralas y vuelve a ejecutar el instalador." /SD IDOK
      Abort
    ${EndIf}
  ${EndIf}
  SetOutPath "$INSTDIR"
  File /r "${APP_SOURCE}\*.*"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  Delete "$SMPROGRAMS\NIDUVIA\Configurar NIDUVIA.lnk"
  RMDir "$SMPROGRAMS\NIDUVIA"
  CreateDirectory "$SMPROGRAMS\${APP_NAME}"
  CreateShortcut "$SMPROGRAMS\${APP_NAME}\Configurar Faro.lnk" "$INSTDIR\Niduvia.exe" "--configure"
  WriteRegStr HKLM "Software\Cloudata\Niduvia" "InstallDir" "$INSTDIR"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "DisplayName" "${APP_NAME}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "DisplayVersion" "${PRODUCT_VERSION}"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "Publisher" "Cloudata"
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegStr HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "DisplayIcon" "$INSTDIR\Niduvia.exe"
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "NoModify" 1
  WriteRegDWORD HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia" "NoRepair" 1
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
SectionEnd

Section "Uninstall"
  SetRegView 64
  SetShellVarContext all
  Call un.StopNiduviaService
  StrCpy $0 1
  ExecWait '"$INSTDIR\Niduvia.exe" --cleanup' $0
  ${If} $0 != 0
    SetErrorLevel 1
    MessageBox MB_ICONSTOP "${APP_NAME} no completó la limpieza de su configuración. Vuelve a ejecutar la desinstalación." /SD IDOK
    Abort
  ${EndIf}
  nsExec::ExecToStack '"$SYSDIR\sc.exe" delete Niduvia'
  Pop $0
  Pop $1
  ${If} $0 != 0
  ${AndIf} $0 != ${ERROR_SERVICE_DOES_NOT_EXIST}
  ${AndIf} $0 != ${ERROR_SERVICE_MARKED_FOR_DELETE}
    SetErrorLevel 1
    MessageBox MB_ICONSTOP "No se pudo retirar el servicio de ${APP_NAME}. Código de Windows: $0" /SD IDOK
    Abort
  ${EndIf}
  Delete "$SMPROGRAMS\${APP_NAME}\Configurar Faro.lnk"
  RMDir "$SMPROGRAMS\${APP_NAME}"
  DeleteRegKey HKLM "Software\Microsoft\Windows\CurrentVersion\Uninstall\Niduvia"
  DeleteRegKey HKLM "Software\Cloudata\Niduvia"
  Delete /REBOOTOK "$INSTDIR\*.*"
  RMDir /REBOOTOK "$INSTDIR"
SectionEnd
