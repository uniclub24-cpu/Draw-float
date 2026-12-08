@echo off
chcp 65001 >nul
setlocal
rem ============================================================
rem  DrawFloat PC 태블릿 - 제거 / 끄기
rem  하는 일: 자동실행 해제 + 지금 떠 있는 우리 창만 종료
rem  (사용자의 일반 크롬/엣지는 건드리지 않음)
rem ============================================================
set "DEST=%LOCALAPPDATA%\DrawFloat"
set "STARTUP=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup"

echo.
echo   DrawFloat 끄는 중...

rem --- 감시 스크립트에 "멈춰" 신호: stop.flag 생성 ---
if exist "%DEST%" echo stop> "%DEST%\stop.flag"

rem --- 자동실행 바로가기 제거 ---
attrib -h "%STARTUP%\DrawFloat.lnk" >nul 2>&1
del "%STARTUP%\DrawFloat.lnk" >nul 2>&1

echo   완료. 몇 초 안에 화면이 닫히고 자동실행도 해제됩니다.
echo   완전히 지우려면 이 폴더를 삭제하세요: %DEST%
echo   (숨김 폴더라 탐색기 "숨긴 항목" 보기를 켜야 보입니다.)
echo.
pause
