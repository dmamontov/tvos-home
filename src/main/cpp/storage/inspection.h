#pragma once
#include "storage/filenames.h"
#include "optimizer/optimization.h"
#include <algorithm>
#include <new>
#include <strings.h>
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

// Read-only storage inspection. All paths in the report are relative to the
// caller's canonical volume. Never traverse a symbolic link or another mount.
namespace inspection {
enum Group { Video, Photo, Audio, Package, Archive, Other, Folders, Largest,
             OldPackage, Temporary, Logs, Remnants, Duplicates, Apps,
             AppCache, SpeechData, DisabledUpdates, Groups };

// These are estimates to review, never authorization to erase a package.
// StorageStats.dataBytes includes cacheBytes. APK sizes only cover /data/app.
template<class T>
inline void review(optimization::S name, bool disabledUpdate, int64_t apk,
                   int64_t data, int64_t cache, T* sizes) {
    constexpr int64_t MiB = 1024 * 1024;
    sizes[0] = cache >= MiB ? cache : 0;
    sizes[1] = name == "com.google.android.tts" && cache >= 0 && data >= cache &&
               data-cache >= 16*MiB ? data-cache : 0;
    sizes[2] = disabledUpdate && apk > 0 && name != "com.mitv.tvhome.atv" &&
               name != "com.google.android.tts" && optimization::group(name) < optimization::Protected
               ? apk : 0;
}
constexpr int Limit = 40, Path = 4096, Depth = 36;
constexpr int64_t Day = 86400;
#ifdef __ANDROID__
using Stat = struct stat64;
inline int attr(int fd, const char* name, Stat& s) { return fstatat64(fd,name,&s,AT_SYMLINK_NOFOLLOW); }
inline int info(int fd, Stat& s) { return fstat64(fd,&s); }
#else
using Stat = struct stat;
inline int attr(int fd, const char* name, Stat& s) { return fstatat(fd,name,&s,AT_SYMLINK_NOFOLLOW); }
inline int info(int fd, Stat& s) { return fstat(fd,&s); }
#endif

inline int64_t add(int64_t a, int64_t b) { return a <= INT64_MAX-b ? a+b : INT64_MAX; }
// Folders and largest files are alternate views, never extra disk usage.
template<class T>
inline int64_t chart(const T* bytes, bool junk, int64_t total, int64_t free, float* arcs) {
    int64_t sum=0;
    for (int i=0; i<Groups; ++i) {
        bool include = junk ? (i>=OldPackage && i<=Duplicates) || i>=AppCache : i<Folders || i==Apps;
        int64_t value = include && bytes[i]>0 ? bytes[i] : 0;
        sum=add(sum,value);
        arcs[i]=float(value);
    }
    if (total<0 || free<0 || free>total) total=free=0;
    int64_t visible = junk ? sum : total-free;
    int64_t capacity = junk ? sum : std::max(total,add(sum,free));
    for (int i=0; i<Groups; ++i)
        arcs[i]=capacity ? 360.f*arcs[i]/float(capacity) : 0;
    arcs[Groups]=capacity ? 360.f*float(junk ? capacity : capacity-free)/float(capacity) : 0;
    return visible;
}
inline bool matches(const char* ext, const char* list) {
    if (!ext || !*ext || strlen(ext)>12) return false;
    char key[15] = {'|'};
    int i=1;
    for (; *ext; ++ext) {
        if (*ext=='|') return false;
        key[i++] = char(tolower((unsigned char)*ext));
    }
    key[i] = '|';
    return strstr(list,key) != nullptr;
}
inline int kind(const char* ext) {
    if (matches(ext,"|mp4|mov|mkv|m4v|webm|3gp|avi|wmv|flv|ts|m2ts|mpeg|mpg|vob|")) return Video;
    if (matches(ext,"|jpg|jpeg|png|gif|webp|bmp|heic|heif|avif|dng|tiff|")) return Photo;
    if (matches(ext,"|mp3|flac|aac|m4a|wav|opus|ogg|wma|ac3|alac|")) return Audio;
    if (matches(ext,"|apk|apks|xapk|apkm|")) return Package;
    if (matches(ext,"|zip|rar|7z|tar|gz|bz2|xz|iso|")) return Archive;
    return Other;
}
inline int stale(const char* ext, int64_t modified, int64_t now) {
    if (modified<=0 || modified>now || now-modified < 7*Day) return -1;
    if (matches(ext,"|tmp|temp|part|crdownload|download|partial|")) return Temporary;
    if (matches(ext,"|log|")) return Logs;
    return now-modified >= 30*Day && kind(ext)==Package ? OldPackage : -1;
}
struct Match {
    char* file = nullptr;
    char* original = nullptr;
    int64_t size = 0;
};
struct Bucket {
    int64_t bytes = 0;
    int count = 0, kept = 0;
    Match rows[Limit]{};
    ~Bucket() {
        for (int i=0; i<kept; ++i) { free(rows[i].file); free(rows[i].original); }
    }
    bool record(const char* path, int64_t size, const char* other = nullptr) {
        bytes = add(bytes,size);
        ++count;
        int i = kept;
        while (i > 0 && (rows[i-1].size < size ||
            (rows[i-1].size == size && strcmp(rows[i-1].file,path)>0))) --i;
        if (i == Limit) return true;
        Match row{strdup(path),other ? strdup(other) : nullptr,size};
        if (!row.file || (other && !row.original)) { free(row.file); free(row.original); return false; }
        if (kept == Limit) { free(rows[kept-1].file); free(rows[kept-1].original); }
        else ++kept;
        memmove(rows+i+1, rows+i, sizeof(Match)*size_t(kept-i-1));
        rows[i] = row;
        return true;
    }
};

constexpr int FolderFlags = O_RDONLY|O_DIRECTORY|O_CLOEXEC|O_NOFOLLOW;
constexpr int FileFlags = O_RDONLY|O_NONBLOCK|O_CLOEXEC|O_NOFOLLOW;
// Reopen a comparison candidate component by component, even if a parent has
// been replaced since enumeration. The relative path comes from readdir.
inline int reopen(int root, const char* path) {
    int parent = root;
    while (const char* slash = strchr(path,'/')) {
        if (slash==path || slash-path>255 || path[0]=='.') {
            if (parent!=root) close(parent);
            return -1;
        }
        char name[256];
        memcpy(name,path,slash-path);
        name[slash-path]=0;
        int next = openat(parent,name,FolderFlags);
        if (parent!=root) close(parent);
        if (next<0) return -1;
        parent=next;
        path=slash+1;
    }
    int fd = path[0]=='.' ? -1 : openat(parent,path,FileFlags);
    if (parent!=root) close(parent);
    return fd;
}

// Bound both the name index and the IO. File size only narrows the search,
// two names are reported as duplicates only after comparing every byte.
struct Copies {
    struct Seen { int64_t size; unsigned offset; };
    static constexpr int Slots=4096;
    Seen seen[Slots]{};
    char pool[256*1024];
    int used=0;
    char left[16384], right[16384];
    int64_t budget=128LL*1024*1024;
    bool limited=false;

    template<class Stop>
    bool same(int root, const char* a, int parent, const char* b, int64_t size, Stop stop) {
        int x = reopen(root,a);
        if (x<0) return false;
        int y = openat(parent,b,FileFlags);
        if (y<0) { close(x); return false; }
        Stat first{},second{};
        bool ok = !info(x,first) && !info(y,second) && S_ISREG(first.st_mode) && S_ISREG(second.st_mode)
            && first.st_size==size && second.st_size==size && first.st_dev==second.st_dev
            && first.st_ino!=second.st_ino;
        for (int64_t pos=0; ok && pos<size;) {
            if (stop()) { ok=false; break; }
            ssize_t n = size-pos<int64_t(sizeof(left)) ? ssize_t(size-pos) : ssize_t(sizeof(left));
            if (budget < 2*n) { limited=true; ok=false; break; }
            budget -= 2*n;
            ok = read(x,left,n)==n && read(y,right,n)==n && !memcmp(left,right,size_t(n));
            pos+=n;
        }
        if (ok) ok = read(x,left,1)==0 && read(y,right,1)==0;
        close(x);
        close(y);
        return ok;
    }
    template<class Stop>
    const char* find(int root, int parent, const char* name, const char* path, int64_t size, Stop stop) {
        if (size<=0) return nullptr;
        if (size>budget/2) { limited=true; return nullptr; }
        unsigned start = unsigned((uint64_t(size)*11400714819323198485ull)>>52);
        for (unsigned i=0; i<12; ++i) {
            auto& item=seen[(start+i)%Slots];
            if (!item.size) {
                size_t n=strlen(path)+1;
                if (used+n>sizeof(pool)) break;
                item={size,unsigned(used)};
                memcpy(pool+used,path,n);
                used+=int(n);
                return nullptr;
            }
            if (size==item.size && same(root,pool+item.offset,parent,name,size,stop)) return pool+item.offset;
            if (stop()) return nullptr;
        }
        limited=true;
        return nullptr;
    }
};

inline bool packageName(const char* s) {
    if (!isalpha((unsigned char)*s) || !strchr(s,'.')) return false;
    for (; *s; ++s) {
        if (*s=='.') { if (!isalpha((unsigned char)s[1])) return false; }
        else if (!isalnum((unsigned char)*s) && *s!='_') return false;
    }
    return true;
}

struct Scan {
    Bucket group[Apps]; // Package statistics arrive later from Android.
    Copies* copies = nullptr;
    int root = -1, visited = 0, skipped = 0;
    int64_t now;
    dev_t device{};
    char path[Path]{};
    bool cleanup, stopped = false;
    explicit Scan(bool junk, int64_t time) : now(time), cleanup(junk) {}
    ~Scan() { free(copies); }
    Scan(const Scan&) = delete;
    Scan& operator=(const Scan&) = delete;

    template<class Stop, class Missing>
    int64_t walk(int fd, int depth, int prefix, bool android, bool packages, Stop& stop, Missing& missing) {
        DIR* dir = fdopendir(fd);
        if (!dir) { close(fd); ++skipped; return -1; }
        int64_t sum = 0;
        while (!stopped) {
            if ((visited & 31)==0 && stop()) { stopped=true; break; }
            errno=0;
            auto* item = readdir(dir);
            if (!item) { if (errno) ++skipped; break; }
            const char* name=item->d_name;
            if (name[0]=='.') continue;
            ++visited;
            int len=int(strlen(name));
            if (prefix+len+2>Path || filenames::decode(name,len,nullptr)<1) { ++skipped; continue; }
            Stat st{};
            if (attr(fd,name,st)<0 || st.st_dev!=device) { ++skipped; continue; }
            memcpy(path+prefix,name,len+1);
            int end=prefix+len;
            if (S_ISDIR(st.st_mode)) {
                if (depth>=Depth) { ++skipped; continue; }
                bool inAndroid = android || (depth==0 && !strcasecmp(name,"Android"));
                bool pkgRoot = depth==1 && android && (!strcasecmp(name,"data") ||
                    !strcasecmp(name,"obb") || !strcasecmp(name,"media"));
                bool orphan = false;
                if (cleanup && inAndroid) {
                    if (packages) {
                        orphan = packageName(name) && missing(name);
                        if (!orphan) continue;
                    } else if (depth==1 && !pkgRoot) continue;
                }
                int child=openat(fd,name,FolderFlags);
                if (child<0) { ++skipped; continue; }
                Stat check{};
                if (info(child,check) || check.st_dev!=device || check.st_ino!=st.st_ino) {
                    close(child); ++skipped; continue;
                }
                path[end]='/';
                int64_t size=walk(child,depth+1,end+1,inAndroid,pkgRoot,stop,missing);
                path[end]=0;
                if (size<0) continue;
                sum=add(sum,size);
                if (orphan && !group[Remnants].record(path,size)) ++skipped;
                if (!cleanup && !depth && !group[Folders].record(path,size)) ++skipped;
            } else if (S_ISREG(st.st_mode) && st.st_size>=0) {
                int64_t size=st.st_size;
                sum=add(sum,size);
                const char* dot=strrchr(name,'.');
                const char* ext=dot ? dot+1 : "";
                if (!cleanup) {
                    if (!group[kind(ext)].record(path,size) || !group[Largest].record(path,size)) ++skipped;
                } else if (!android) {
                    int k=stale(ext,st.st_mtime,now);
                    if (k>=0) {
                        if (!group[k].record(path,size)) ++skipped;
                    } else if (copies && st.st_nlink==1) {
                        auto cancelled=[&](){ if (!stopped && stop()) stopped=true; return stopped; };
                        const char* match=copies->find(root,fd,name,path,size,cancelled);
                        if (match && !group[Duplicates].record(path,size,match)) ++skipped;
                    }
                }
            }
        }
        closedir(dir);
        return sum;
    }

    template<class Stop, class Missing>
    bool run(const char* folder, Stop stop, Missing missing) {
        if (!folder || folder[0]!='/' || !folder[1]) return false;
        root=open(folder,FolderFlags);
        if (root<0) return false;
        Stat s{};
        if (info(root,s)<0) { close(root); return false; }
        device=s.st_dev;
        if (cleanup) {
            void* raw=malloc(sizeof(Copies));
            if (raw) copies=new(raw) Copies;
            else ++skipped;
        }
        bool ok=walk(root,0,0,false,false,stop,missing)>=0 && !stopped;
        root=-1; // closed by closedir
        return ok;
    }
};
} // namespace inspection
