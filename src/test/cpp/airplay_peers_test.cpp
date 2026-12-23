// Synthetic identifiers only. No AirPlay sender or network access required.
#include "airplay/airplay_peers.h"
#include <cassert>
#include <cstdlib>
#include <thread>
#include <vector>

static std::string synthetic(int n) {
    return std::string(1, char('A' + n)) + std::string(42, 'A') + "=";
}
int main() {
    char dir[] = "./pairs-XXXXXX";
    assert(mkdtemp(dir));
    std::string identity = std::string(dir) + "/display.pem";
    auto file = identity + ".peers";
    auto first = synthetic(1);
    {
        airplay::Peers store;
        store.init(identity.c_str());
        assert(!store.known(first.c_str()));
        assert(!store.remember(nullptr));
        assert(!store.remember("invalid"));
        assert(!store.remember(std::string(44, '=').c_str()));
        assert(store.remember(first.c_str()));
        assert(store.remember(first.c_str()));
        struct stat info{};
        assert(!stat(file.c_str(), &info) && (info.st_mode & 0777) == 0600);
    }
    airplay::Peers store;
    store.init(identity.c_str());
    assert(store.known(first.c_str()));
    assert(!store.known(synthetic(2).c_str()));
    std::vector<std::thread> workers;
    for (int j = 2; j <= 16; j++)
        workers.emplace_back([&,j] { assert(store.remember(synthetic(j).c_str())); });
    for (auto& t : workers) t.join();
    assert(!store.remember(synthetic(17).c_str()));
    for (int j = 1; j <= 16; j++) assert(store.known(synthetic(j).c_str()));
    assert(!chmod(file.c_str(), 0644));
    assert(!store.known(first.c_str()));
    assert(!chmod(file.c_str(), 0600) && !truncate(file.c_str(), 61));
    assert(!store.known(first.c_str()));
    assert(store.remember(first.c_str()));
    assert(!store.known(synthetic(2).c_str()));
    assert(!unlink(file.c_str()) && !store.known(first.c_str()));
    assert(!rmdir(dir));
    puts("AirPlay peers: restart, duplicates, concurrency, quota, permissions, truncation, reset OK");
}
