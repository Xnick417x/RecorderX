package com.zygisk_enc.RecorderX;

interface IShizukuShellService {
    void destroy() = 16777114;
    String exec(String command) = 1;
    String readFile(String path) = 2;
}
