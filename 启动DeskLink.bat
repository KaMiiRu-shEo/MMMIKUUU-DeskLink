@echo off
chcp 65001 >nul
rem ================================================================
rem DeskLink PC Agent 一键启动脚本（放在项目根目录）
rem
rem 首次使用：先把 pc_agent\config.example.json 复制为 pc_agent\config.json，
rem 再把 token 换成自己的随机字符串（生成方法见 pc_agent\config.example.说明.md）。
rem 本脚本所有路径都用 %~dp0 相对定位，整个项目换目录也能用。
rem ================================================================
title DeskLink PC Agent

setlocal
cd /d "%~dp0"

set "PYTHON_EXE=%~dp0.venv\Scripts\python.exe"
set "AGENT_MAIN=%~dp0pc_agent\main.py"
set "AGENT_CONFIG=%~dp0pc_agent\config.json"

if not exist "%PYTHON_EXE%" (
    echo [错误] 找不到 .venv\Scripts\python.exe，请先跑任务 01 装环境。
    echo        预期位置：%PYTHON_EXE%
    pause
    exit /b 1
)

if not exist "%AGENT_MAIN%" (
    echo [错误] 找不到 pc_agent\main.py，请把本脚本放在项目根目录。
    pause
    exit /b 1
)

if not exist "%AGENT_CONFIG%" (
    echo [提示] 首次使用请先复制 pc_agent\config.example.json 为 pc_agent\config.json，
    echo        再填入自己的 token（参考 pc_agent\config.example.说明.md）。
    echo.
)

echo 正在启动 DeskLink PC Agent（端口 8765）...
echo 关闭本窗口或按 Ctrl+C 可停止服务。
echo.

"%PYTHON_EXE%" "%AGENT_MAIN%"
set "EXIT_CODE=%ERRORLEVEL%"

echo.
echo DeskLink PC Agent 已退出，退出码 %EXIT_CODE%。
pause
exit /b %EXIT_CODE%
