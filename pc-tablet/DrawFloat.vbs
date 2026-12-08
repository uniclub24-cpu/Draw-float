' ============================================================
'  DrawFloat PC 태블릿 런처 (숨김 / 백그라운드 / 자동 재실행)
'  - 설치된 브라우저(Chrome/Edge)를 키오스크(전체화면)로 띄움
'  - 창을 닫아도 다시 떠서 "종료가 안 되는" 백그라운드 디스플레이로 동작
'  - 이 스크립트 자체는 wscript로 창 없이(숨김) 돈다
'  - 멈추려면 같은 폴더에 stop.flag 파일이 생기면 종료 (Uninstall.bat가 만듦)
' ============================================================
Option Explicit
Dim fso, sh, base, htmlPath, htmlUrl, udir, browser, procKey, args, flag

Set fso = CreateObject("Scripting.FileSystemObject")
Set sh  = CreateObject("WScript.Shell")

base     = fso.GetParentFolderName(WScript.ScriptFullName)
htmlPath = base & "\tablet.html"
htmlUrl  = "file:///" & Replace(htmlPath, "\", "/")
udir     = base & "\profile"                ' 전용 프로필(설정·캐시가 여기 남음)
flag     = base & "\stop.flag"
procKey  = "--user-data-dir=" & udir        ' 우리 창만 구분하는 표시

If fso.FileExists(flag) Then fso.DeleteFile flag

browser = FindBrowser()
If browser = "" Then
  MsgBox "Chrome 또는 Edge를 찾지 못했어요. 둘 중 하나를 설치한 뒤 다시 실행해 주세요.", 48, "DrawFloat"
  WScript.Quit
End If

args = " --app=""" & htmlUrl & """" & _
       " --user-data-dir=""" & udir & """" & _
       " --kiosk --start-fullscreen --no-first-run --no-default-browser-check" & _
       " --disable-session-crashed-bubble --disable-infobars --hide-crash-restore-bubble" & _
       " --overscroll-history-navigation=0 --disable-features=TranslateUI,Translate"

' ---- 감시 루프: 닫히면 다시 띄운다 ----
Do
  If fso.FileExists(flag) Then
    KillOurs                ' 우리 키오스크 창만 종료
    fso.DeleteFile flag
    WScript.Quit
  End If
  If Not Alive() Then
    sh.Run """" & browser & """" & args, 0, False   ' 0 = 창 숨김 실행
    WScript.Sleep 4000
  End If
  WScript.Sleep 4000
Loop

' ---- 브라우저 경로 찾기 (Chrome 우선, 없으면 Edge) ----
Function FindBrowser()
  Dim p, cands
  cands = Array( _
    sh.ExpandEnvironmentStrings("%ProgramFiles%") & "\Google\Chrome\Application\chrome.exe", _
    sh.ExpandEnvironmentStrings("%ProgramFiles(x86)%") & "\Google\Chrome\Application\chrome.exe", _
    sh.ExpandEnvironmentStrings("%LocalAppData%") & "\Google\Chrome\Application\chrome.exe", _
    sh.ExpandEnvironmentStrings("%ProgramFiles%") & "\Microsoft\Edge\Application\msedge.exe", _
    sh.ExpandEnvironmentStrings("%ProgramFiles(x86)%") & "\Microsoft\Edge\Application\msedge.exe")
  For Each p In cands
    If fso.FileExists(p) Then FindBrowser = p : Exit Function
  Next
  FindBrowser = ""
End Function

' ---- 우리 프로필로 뜬 브라우저가 살아있나 ----
Function Alive()
  Dim wmi, procs, pr, cl
  Alive = False
  On Error Resume Next
  Set wmi = GetObject("winmgmts:\\.\root\cimv2")
  Set procs = wmi.ExecQuery("SELECT CommandLine FROM Win32_Process WHERE Name='chrome.exe' OR Name='msedge.exe'")
  For Each pr In procs
    cl = pr.CommandLine
    If Not IsNull(cl) Then
      If InStr(cl, procKey) > 0 Then Alive = True
    End If
  Next
  On Error GoTo 0
End Function

' ---- 우리 프로필 창만 골라 종료 (사용자의 일반 크롬은 안 건드림) ----
Sub KillOurs()
  Dim wmi, procs, pr, cl
  On Error Resume Next
  Set wmi = GetObject("winmgmts:\\.\root\cimv2")
  Set procs = wmi.ExecQuery("SELECT ProcessId,CommandLine FROM Win32_Process WHERE Name='chrome.exe' OR Name='msedge.exe'")
  For Each pr In procs
    cl = pr.CommandLine
    If Not IsNull(cl) Then
      If InStr(cl, procKey) > 0 Then pr.Terminate()
    End If
  Next
  On Error GoTo 0
End Sub
