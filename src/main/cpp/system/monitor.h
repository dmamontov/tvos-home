#pragma once
#include <algorithm>
#include <ctype.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <time.h>
#include <unistd.h>

namespace monitor {
// All state belongs to one visible panel. No sampler or cache survives dismissal.
enum Slot { Time, Process, Total, Idle, Rx, Tx, Cpu, LocalCpu, Down, Up, Temperature,
            Ram, Disk, Zone, Count };

inline int64_t fraction(int64_t part, int64_t whole) {
    if (part < 0 || whole <= 0) return -1;
    if (part >= whole) return 100;
    return int64_t(100.0 * double(part) / double(whole) + .5);
}
inline int64_t rate(int64_t before, int64_t now, int64_t elapsed) {
    if (before < 0 || now < before || elapsed <= 0 || elapsed > 15000) return -1;
    double bytes = double(now - before) * 1000 / elapsed;
    return bytes < double(INT64_MAX) ? int64_t(bytes) : -1;
}
inline bool load(const char* file, char* out, int cap) {
    FILE* f = fopen(file, "r");
    if (!f) return false;
    bool ok = fgets(out, cap, f) != nullptr;
    fclose(f);
    return ok;
}
inline int64_t millis(clockid_t kind) {
    timespec t{};
    return clock_gettime(kind, &t) == 0 ? int64_t(t.tv_sec)*1000 + t.tv_nsec/1000000 : -1;
}

inline int temperature(int64_t& zone) {
    // Never label a battery, Wi-Fi or board reading as a CPU temperature.
    char path[96], value[80];
    if (zone == 0) {
        zone = -1;
        for (int i=0; i<32; ++i) {
            snprintf(path, sizeof(path), "/sys/class/thermal/thermal_zone%d/type", i);
            if (!load(path,value,sizeof(value))) continue;
            for (char* p = value; *p; ++p) *p = char(tolower((unsigned char)*p));
            if (strstr(value,"cpu") || !strncmp(value,"soc",3) || !strncmp(value,"mtktscpu",8)) {
                zone = i + 1;
                break;
            }
        }
    }
    if (zone < 1 || zone > 32) return -1;
    snprintf(path,sizeof(path),"/sys/class/thermal/thermal_zone%d/temp",int(zone-1));
    if (!load(path,value,sizeof(value))) return -1;
    long v = strtol(value,nullptr,10);
    if (v >= 1000 && v <= 130000) v = (v + 500)/1000;
    return v > 0 && v <= 130 ? int(v) : -1;
}

template<typename T>
inline void sample(T* a, int64_t now, int64_t proc, int cores, const char* stat,
                   int64_t rx, int64_t tx, int64_t freeRam, int64_t ram, int64_t freeDisk, int64_t disk) {
    int64_t elapsed = a[Time] > 0 && now > a[Time] ? now - a[Time] : 0;
    a[Down] = rate(a[Rx],rx,elapsed);
    a[Up] = rate(a[Tx],tx,elapsed);
    a[Rx] = rx;
    a[Tx] = tx;
    a[Ram] = freeRam >= 0 && freeRam <= ram ? fraction(ram-freeRam,ram) : -1;
    a[Disk] = freeDisk >= 0 && freeDisk <= disk ? fraction(disk-freeDisk,disk) : -1;
    a[LocalCpu] = elapsed > 0 && elapsed <= 15000 && a[Process] >= 0 && proc >= a[Process] && cores > 0
        ? fraction(proc-a[Process],elapsed*cores) : -1;
    a[Time] = now;
    a[Process] = proc;
    unsigned long long ticks[8]{};
    int64_t total = 0, idle = 0;
    a[Cpu] = -1;
    if (stat && sscanf(stat,"cpu %llu %llu %llu %llu %llu %llu %llu %llu",
        ticks,ticks+1,ticks+2,ticks+3,ticks+4,ticks+5,ticks+6,ticks+7) >= 4) {
        for (auto v : ticks) {
            if (v > uint64_t(INT64_MAX / 8)) { total = 0; break; }
            total += int64_t(v);
        }
        if (total > 0) idle = int64_t(ticks[3] + ticks[4]);
        if (elapsed > 0 && elapsed <= 15000 && a[Total] > 0 && total > a[Total] &&
            a[Idle] >= 0 && idle >= a[Idle]) {
            int64_t delta = total-a[Total];
            a[Cpu] = fraction(delta - (idle-a[Idle]),delta);
        }
    }
    a[Total] = total;
    a[Idle] = idle;
}

// Android's cpuinfo service supplies the system load when /proc/stat is restricted.
// Read the three busiest named processes without retaining the rest of the dump.
struct Tasks {
    int total = -1;
    int percent[3]{};
    char name[3][96]{};
    void parse(char* dump) {
        char* state = nullptr;
        for (char* line = strtok_r(dump,"\n",&state); line; line = strtok_r(nullptr,"\n",&state)) {
            while (*line == ' ' || *line == '\t') ++line;
            char* end;
            double value = strtod(line,&end);
            if (end == line || *end != '%' || !(value >= 0 && value <= 6400)) continue;
            int pct = int(value + .5);
            char* p = end+1;
            while (*p == ' ') ++p;
            if (!strncmp(p,"TOTAL",5)) { if (pct <= 100) total = pct; continue; }
            if (!isdigit((unsigned char)*p)) continue;
            while (isdigit((unsigned char)*p)) ++p;
            if (*p != '/') continue;
            ++p;
            char* stop = strstr(p,": ");
            if (!stop || stop == p || stop-p >= 96) continue;
            for (int i=0; i<3; ++i) if (pct > percent[i]) {
                for (int k=2; k>i; --k) {
                    memcpy(name[k],name[k-1],sizeof(name[k]));
                    percent[k] = percent[k-1];
                }
                percent[i] = pct;
                memcpy(name[i],p,stop-p);
                name[i][stop-p] = 0;
                break;
            }
        }
    }
};
} // namespace monitor
