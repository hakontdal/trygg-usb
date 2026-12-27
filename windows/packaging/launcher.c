/*
 * Startprogram for TryggUSB. Startar Java-programmet med køyretida som følgjer med i pakken.
 *
 * MAIN_CLASS, JAVA_EXE og WAIT blir sette av build-package.sh.
 * WAIT=1 gir konsollprogram som ventar og gir vidare sluttkoden.
 */
#define UNICODE
#define _UNICODE
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <shellapi.h>
#include <stdio.h>
#include <wchar.h>

#define LIMIT 32000

static int fail(const wchar_t *text) {
#if WAIT
    fwprintf(stderr, L"%ls\n", text);
#else
    MessageBoxW(NULL, text, L"TryggUSB", MB_OK | MB_ICONERROR);
#endif
    return 2;
}

/* Alt etter programnamnet, slik brukaren skreiv det. */
static const wchar_t *arguments(void) {
    const wchar_t *p = GetCommandLineW();
    if (*p == L'"') {
        for (p++; *p && *p != L'"'; p++) { }
        if (*p) p++;
    } else {
        while (*p && *p != L' ' && *p != L'\t') p++;
    }
    while (*p == L' ' || *p == L'\t') p++;
    return p;
}

static int run(void) {
    static wchar_t exe[LIMIT], home[LIMIT], java[LIMIT], command[LIMIT];
    DWORD length = GetModuleFileNameW(NULL, exe, LIMIT);
    if (length == 0 || length >= LIMIT) return fail(L"Fann ikkje programmappa.");
    wcscpy(home, exe);
    wchar_t *slash = wcsrchr(home, L'\\');
    if (!slash) return fail(L"Fann ikkje programmappa.");
    *slash = 0;
    if (_snwprintf(java, LIMIT, L"%ls\\runtime\\bin\\%ls", home, JAVA_EXE) < 0
            || GetFileAttributesW(java) == INVALID_FILE_ATTRIBUTES)
        return fail(L"Mappa \u00ABruntime\u00BB manglar. Pakk ut heile zip-fila f\u00F8r du startar.");

    /* Desse kan f\u00E5 Java til \u00E5 lasta framand kode, s\u00E5 dei f\u00E5r ikkje bli med vidare. */
    SetEnvironmentVariableW(L"JAVA_TOOL_OPTIONS", NULL);
    SetEnvironmentVariableW(L"_JAVA_OPTIONS", NULL);
    SetEnvironmentVariableW(L"JDK_JAVA_OPTIONS", NULL);
    SetEnvironmentVariableW(L"CLASSPATH", NULL);

    if (_snwprintf(command, LIMIT,
            L"\"%ls\" -Xmx512m -Djava.util.logging.config.class=no.tryggusb.windows.LogSetup --enable-native-access=ALL-UNNAMED \"-Dtryggusb.launcher=%ls\" -cp \"%ls\\app\\*\" %ls %ls",
            java, exe, home, MAIN_CLASS, arguments()) < 0)
        return fail(L"Kommandolinja er for lang.");

    STARTUPINFOW startup = { .cb = sizeof startup };
    PROCESS_INFORMATION process;
    /* Gjeldande mappe blir vidaref\u00F8rt, slik at relative stiar i argumenta framleis stemmer. */
    if (!CreateProcessW(java, command, NULL, NULL, WAIT, 0, NULL, NULL, &startup, &process))
        return fail(L"Kunne ikkje starta Java. Tryggleiksprogrammet p\u00E5 maskina kan ha stoppa det.");
    DWORD code = 0;
#if WAIT
    WaitForSingleObject(process.hProcess, INFINITE);
    GetExitCodeProcess(process.hProcess, &code);
#endif
    CloseHandle(process.hThread);
    CloseHandle(process.hProcess);
    return (int)code;
}

#if WAIT
int main(void) { return run(); }
#else
int WINAPI WinMain(HINSTANCE instance, HINSTANCE previous, LPSTR line, int show) { return run(); }
#endif
