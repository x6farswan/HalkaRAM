package com.halkaram.manager.shizuku;

import android.os.Bundle;

interface IRamUserService {
    Bundle readProcMeminfo() = 1;
    Bundle readDumpsysMeminfo() = 2;
    Bundle applyInitialGrants() = 3;
    int getServiceUid() = 4;
    void destroy() = 16777114;
}
