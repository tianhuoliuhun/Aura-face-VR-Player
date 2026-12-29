#include <windows.h>
#include <shlobj.h>
#include <string>
#include <vector>

static std::wstring getRuntimeDir(DWORD payloadSize) {
    wchar_t localApp[MAX_PATH] = {0};
    if (SUCCEEDED(SHGetFolderPathW(nullptr, CSIDL_LOCAL_APPDATA, nullptr, 0, localApp))) {
        return std::wstring(localApp) + L"\\AuraLens\\singlefile_rt_" + std::to_wstring(payloadSize);
    }
    wchar_t tmp[MAX_PATH] = {0};
    GetTempPathW(MAX_PATH, tmp);
    return std::wstring(tmp) + L"AuraLens_rt_" + std::to_wstring(payloadSize);
}

static bool fileExists(const std::wstring& path) {
    DWORD a = GetFileAttributesW(path.c_str());
    return a != INVALID_FILE_ATTRIBUTES && !(a & FILE_ATTRIBUTE_DIRECTORY);
}

static bool extractResourceToFile(int resId, const std::wstring& outPath) {
    HRSRC hr = FindResourceW(nullptr, MAKEINTRESOURCEW(resId), RT_RCDATA);
    if (!hr) return false;
    DWORD sz = SizeofResource(nullptr, hr);
    HGLOBAL hg = LoadResource(nullptr, hr);
    if (!hg || sz == 0) return false;
    const void* data = LockResource(hg);
    if (!data) return false;

    HANDLE hf = CreateFileW(outPath.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (hf == INVALID_HANDLE_VALUE) return false;
    const char* ptr = static_cast<const char*>(data);
    DWORD left = sz;
    while (left > 0) {
        DWORD chunk = left > 4 * 1024 * 1024 ? 4 * 1024 * 1024 : left;
        DWORD written = 0;
        if (!WriteFile(hf, ptr, chunk, &written, nullptr) || written == 0) {
            CloseHandle(hf);
            return false;
        }
        ptr += written;
        left -= written;
    }
    CloseHandle(hf);
    return true;
}

static void runHidden(std::wstring cmdLine) {
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESHOWWINDOW;
    si.wShowWindow = SW_HIDE;
    PROCESS_INFORMATION pi{};
    if (CreateProcessW(nullptr, cmdLine.data(), nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi)) {
        WaitForSingleObject(pi.hProcess, INFINITE);
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);
    }
}

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR, int) {
    HRSRC hr = FindResourceW(nullptr, MAKEINTRESOURCEW(101), RT_RCDATA);
    if (!hr) {
        MessageBoxW(nullptr, L"Missing embedded runtime payload.", L"Aura Lens", MB_ICONERROR);
        return 1;
    }
    DWORD payloadSize = SizeofResource(nullptr, hr);
    std::wstring rtDir = getRuntimeDir(payloadSize);
    std::wstring exePath = rtDir + L"\\AuraLens-Windows-x64-portable\\AuraLens.exe";

    if (!fileExists(exePath)) {
        CreateDirectoryW((rtDir.substr(0, rtDir.rfind(L'\\'))).c_str(), nullptr);
        CreateDirectoryW(rtDir.c_str(), nullptr);
        std::wstring zipPath = rtDir + L"\\payload.zip";
        if (!extractResourceToFile(101, zipPath)) {
            MessageBoxW(nullptr, L"Failed to extract runtime package.", L"Aura Lens", MB_ICONERROR);
            return 2;
        }
        // Built-in Windows 10/11 bsdtar extracts zip ~10x faster than PowerShell Expand-Archive
        std::wstring cmd = L"tar.exe -xf \"" + zipPath + L"\" -C \"" + rtDir + L"\"";
        runHidden(cmd);
        DeleteFileW(zipPath.c_str());
    }

    if (!fileExists(exePath)) {
        MessageBoxW(nullptr, L"Runtime executable not found after extraction.", L"Aura Lens", MB_ICONERROR);
        return 3;
    }

    // Remove portable.flag so settings & downloaded models persist safely in %LOCALAPPDATA%\AuraLens
    std::wstring flagPath = rtDir + L"\\AuraLens-Windows-x64-portable\\portable.flag";
    DeleteFileW(flagPath.c_str());

    std::wstring workDir = rtDir + L"\\AuraLens-Windows-x64-portable";
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi{};
    std::wstring launchCmd = L"\"" + exePath + L"\"";
    if (CreateProcessW(nullptr, launchCmd.data(), nullptr, nullptr, FALSE, 0, nullptr, workDir.c_str(), &si, &pi)) {
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);
    }
    return 0;
}
