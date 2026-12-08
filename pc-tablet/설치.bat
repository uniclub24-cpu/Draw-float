@echo off
chcp 65001 >nul
setlocal
rem ============================================================
rem  DrawFloat PC 태블릿 - 설치 (한 번만 실행)
rem  하는 일: 숨김 폴더로 복사 + 로그인 시 자동실행 등록 + 지금 바로 실행
rem ============================================================
set "DEST=%LOCALAPPDATA%\DrawFloat"
set "STARTUP=%APPDATA%\Microsoft\Windows\Start Menu\Programs\Startup"

echo.
echo   DrawFloat 설치 중...
echo.

if not exist "%DEST%" mkdir "%DEST%"
copy /y "%~dp0tablet.html"    "%DEST%\" >nul
copy /y "%~dp0DrawFloat.vbs"  "%DEST%\" >nul
copy /y "%~dp0제거.bat"        "%DEST%\" >nul

rem --- 로그인 시 자동실행 (바로가기를 시작프로그램 폴더에) ---
powershell -NoProfile -Command ^
 "$w=New-Object -ComObject WScript.Shell; $s=$w.CreateShortcut('%STARTUP%\DrawFloat.lnk'); $s.TargetPath='%WINDIR%\System32\wscript.exe'; $s.Arguments='\"%DEST%\DrawFloat.vbs\"'; $s.WindowStyle=7; $s.WorkingDirectory='%DEST%'; $s.Save()"

rem --- 설치 파일 숨김 처리 ---
attrib +h "%DEST%" >nul 2>&1
attrib +h "%DEST%\*" >nul 2>&1
attrib +h "%STARTUP%\DrawFloat.lnk" >nul 2>&1

if exist "%DEST%\stop.flag" del "%DEST%\stop.flag" >nul 2>&1

rem --- 지금 바로 실행 ---
start "" wscript.exe "%DEST%\DrawFloat.vbs"

echo   설치 완료!
echo.
echo   - 잠시 뒤 전체화면 태블릿 화면이 뜹니다.
echo   - 처음 한 번만: 화면에서 [테이블 번호 / 매장 이름표 / 공개 키] 입력 후 "저장하고 시작".
echo   - 이제 PC를 켤 때마다 자동으로 다시 뜹니다.
echo   - 창을 닫아도 백그라운드에서 다시 띄웁니다.
echo.
echo   끄고 싶을 때: 숨김 폴더( %DEST% )의  제거.bat  실행.
echo.
pause
