; ============================================================================
;  DSH Connect - single-file Windows x86_64 installer (NSIS 3.08+)
;
;  Built on Linux with:
;    makensis -D... installer/DSH-Connect.nsi
;  The "Target amd64-unicode" directive requires NSIS >= 3.08 and makes the
;  installer stub a PE32+ (x86-64) executable (the default stub is 32-bit).
;
;  All paths below are compile-time defines supplied by build-installer.sh.
; ============================================================================

Unicode true
Target amd64-unicode
!ifndef COMPRESSOR
  !define COMPRESSOR "zlib"
!endif
!if "${COMPRESSOR}" == "lzma"
  SetCompressor /SOLID lzma
  SetCompressorDictSize 32
!else
  SetCompressor /SOLID zlib
!endif
CRCCheck on

!include "MUI2.nsh"

; ---------------------------------------------------------------- metadata --
!define PRODUCT_NAME "DSH Connect"
!define COMPANY_NAME "DSH Connect"
!define UNINST_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\${PRODUCT_NAME}"

!ifndef PRODUCT_VERSION
  !define PRODUCT_VERSION "0.0.0-test"
!endif

; Four-part numeric version for the PE VERSIONINFO resource (Windows requires
; exactly four 16-bit numbers here, so the human-readable version is separate).
!ifndef VI_VERSION
  !define VI_VERSION "0.0.0.0"
!endif

; Absolute path (forward slashes fine on Linux) to the staged app directory,
; i.e. the directory that contains "DSH Mobile.exe", "app.jar", "runtime/".
!ifndef STAGE_DIR
  !error "STAGE_DIR is not defined; pass -DSTAGE_DIR=/abs/path/to/stage"
!endif

!ifndef OUTFILE
  !define OUTFILE "DSH-Connect-Setup-test.exe"
!endif

; What the shortcuts launch. Defaults to the "plain javaw.exe -jar" variant,
; which is the variant verified in this packaging test. For a jpackage/Launch4j
; app-image, override e.g. -DLAUNCHER="app\DSH Connect.exe" -DLAUNCHER_ARGS="".
!ifndef LAUNCHER
  !define LAUNCHER "app\runtime\bin\javaw.exe"
!endif
!ifndef LAUNCHER_ARGS
  !define LAUNCHER_ARGS "-Xms64m -Xmx768m -XX:+UseG1GC -XX:+UseStringDeduplication -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 -XX:G1PeriodicGCInterval=60000 -XX:+G1PeriodicGCInvokesConcurrent -jar $\"$INSTDIR\app\app.jar$\""
!endif
!ifndef LAUNCHER_ICON
  !define LAUNCHER_ICON "app\DSH Mobile.exe"
!endif

; Payload size in KiB, shown by "Programs and Features".
!ifndef ESTIMATED_SIZE_KB
  !define ESTIMATED_SIZE_KB 25000
!endif

Name "${PRODUCT_NAME}"
OutFile "${OUTFILE}"
InstallDir "$PROGRAMFILES64\${PRODUCT_NAME}"
InstallDirRegKey HKLM "Software\${PRODUCT_NAME}" "InstallDir"
RequestExecutionLevel admin
BrandingText "${PRODUCT_NAME} ${PRODUCT_VERSION}"

VIProductVersion "${VI_VERSION}"
VIAddVersionKey /LANG=1033 "ProductName"     "${PRODUCT_NAME}"
VIAddVersionKey /LANG=1033 "CompanyName"     "${COMPANY_NAME}"
VIAddVersionKey /LANG=1033 "FileDescription" "${PRODUCT_NAME} Setup"
VIAddVersionKey /LANG=1033 "FileVersion"     "${VI_VERSION}"
VIAddVersionKey /LANG=1033 "ProductVersion"  "${VI_VERSION}"
VIAddVersionKey /LANG=1033 "LegalCopyright"  "${COMPANY_NAME}"

!define MUI_ABORTWARNING
!define MUI_FINISHPAGE_RUN "$INSTDIR\${LAUNCHER}"
!define MUI_FINISHPAGE_RUN_PARAMETERS "${LAUNCHER_ARGS}"
!define MUI_FINISHPAGE_RUN_TEXT "Run ${PRODUCT_NAME}"

!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_DIRECTORY
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH

!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES

!insertmacro MUI_LANGUAGE "English"

; ------------------------------------------------------------------ helpers --
Function .onInit
  ; 64-bit installer: make sure HKLM writes land in the native 64-bit view.
  SetRegView 64
FunctionEnd

Function StopRunningInstances
  Push $0
  Push $1
  InitPluginsDir
  File "/oname=$PLUGINSDIR\stop-dsh-connect.ps1" "stop-dsh-connect.ps1"
  System::Call 'kernel32::SetEnvironmentVariable(t "DSH_INSTDIR", t "$INSTDIR")'
  ReadRegStr $0 HKLM "Software\${PRODUCT_NAME}" "InstallDir"
  System::Call 'kernel32::SetEnvironmentVariable(t "DSH_PREV_INSTDIR", t "$0")'
  DetailPrint "Stopping running ${PRODUCT_NAME} processes..."
  nsExec::ExecToStack '"$SYSDIR\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File "$PLUGINSDIR\stop-dsh-connect.ps1"'
  Pop $0
  Pop $1
  Delete "$PLUGINSDIR\stop-dsh-connect.ps1"
  Pop $1
  Pop $0
FunctionEnd

; ------------------------------------------------------------------ install --
Section "DSH Connect (required)" SecMain
  SetShellVarContext all          ; shortcuts for every user
  SetRegView 64
  Call StopRunningInstances
  SetOutPath "$INSTDIR"
  SetOutPath "$INSTDIR\app"
  File /r "${STAGE_DIR}\app\*.*"

  SetOutPath "$INSTDIR"
  CreateShortCut "$SMPROGRAMS\${PRODUCT_NAME}.lnk" \
                 "$INSTDIR\${LAUNCHER}" \
                 "${LAUNCHER_ARGS}" \
                 "$INSTDIR\${LAUNCHER_ICON}" 0
  CreateShortCut "$DESKTOP\${PRODUCT_NAME}.lnk" \
                 "$INSTDIR\${LAUNCHER}" \
                 "${LAUNCHER_ARGS}" \
                 "$INSTDIR\${LAUNCHER_ICON}" 0
  CreateShortCut "$SMPROGRAMS\Uninstall ${PRODUCT_NAME}.lnk" "$INSTDIR\Uninstall.exe"

  WriteUninstaller "$INSTDIR\Uninstall.exe"

  ; ---- "Programs and Features" entry (64-bit registry view) ----
  WriteRegStr HKLM "Software\${PRODUCT_NAME}" "InstallDir" "$INSTDIR"
  WriteRegStr HKLM "Software\${PRODUCT_NAME}" "Version"    "${PRODUCT_VERSION}"

  WriteRegStr   HKLM "${UNINST_KEY}" "DisplayName"          "${PRODUCT_NAME}"
  WriteRegStr   HKLM "${UNINST_KEY}" "DisplayVersion"       "${PRODUCT_VERSION}"
  WriteRegStr   HKLM "${UNINST_KEY}" "Publisher"            "${COMPANY_NAME}"
  WriteRegStr   HKLM "${UNINST_KEY}" "InstallLocation"      "$INSTDIR"
  WriteRegStr   HKLM "${UNINST_KEY}" "DisplayIcon"          "$INSTDIR\${LAUNCHER_ICON},0"
  WriteRegStr   HKLM "${UNINST_KEY}" "UninstallString"      "$\"$INSTDIR\Uninstall.exe$\""
  WriteRegStr   HKLM "${UNINST_KEY}" "QuietUninstallString" "$\"$INSTDIR\Uninstall.exe$\" /S"
  WriteRegDWORD HKLM "${UNINST_KEY}" "NoModify" 1
  WriteRegDWORD HKLM "${UNINST_KEY}" "NoRepair" 1
  WriteRegDWORD HKLM "${UNINST_KEY}" "EstimatedSize" ${ESTIMATED_SIZE_KB}
SectionEnd

; ---------------------------------------------------------------- uninstall --
Section "Uninstall"
  SetShellVarContext all
  SetRegView 64

  Delete "$SMPROGRAMS\${PRODUCT_NAME}.lnk"
  Delete "$SMPROGRAMS\Uninstall ${PRODUCT_NAME}.lnk"
  Delete "$DESKTOP\${PRODUCT_NAME}.lnk"

  DeleteRegKey HKLM "${UNINST_KEY}"
  DeleteRegKey HKLM "Software\${PRODUCT_NAME}"

  RMDir /r "$INSTDIR\app"
  Delete "$INSTDIR\Uninstall.exe"
  RMDir "$INSTDIR"
SectionEnd
