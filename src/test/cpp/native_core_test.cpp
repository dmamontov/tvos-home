// Host-only checks for the bounded text, directory, bitmap and layout routines.
#include "graphics/icon.h"
#include "optimizer/policy.h"
#include "airplay/airplay_clock.h"
#include "airplay/airplay_bars.h"
#include "common/words.h"
#include "home/home.h"
#include "home/home_features.h"
#include "catalog/catalog.h"
#include "catalog/catalog_writer.h"
#include "optimizer/checklist.h"
#include "storage/storage.h"
#include "storage/directory.h"
#include "system/monitor.h"
#include "storage/inspection.h"
#include "home/wallpapers.h"
#include "media/timeline.h"
#include "graphics/artwork.h"
#include "system/profiles.h"
#include "catalog/viewers.h"
#include "catalog/families.h"
#include "catalog/sections.h"
#include "system/display.h"
#include "media/watch.h"
#include "media/watch_writer.h"
#include "home/scene.h"
#include "catalog/content.h"
#include "media/captions.h"
#include "catalog/cloud.h"
#include "storage/metadata_writer.h"
#include "catalog/stremio.h"
#include "catalog/offers.h"
#include "catalog/shelf.h"
#include "catalog/feeds.h"
#include "weather/forecast.h"
#include "weather/weather_feed.h"
#include "storage/cache_writer.h"
#include "storage/card_writer.h"
#include "presentation/css_layers.h"
#include "presentation/slides.h"
#include "presentation/page_scroll.h"
#include "presentation/presentation_wire.h"
#include "presentation/presentation_parts.h"
#include "storage/settings_archive.h"
#include "home/menu.h"
#include "weather/places.h"
#include "home/overlay.h"
#include "system/remote.h"
#include "transfer/receive.h"
#include "transfer/qr_link.h"
#include <algorithm>
#include <cassert>
#include <climits>
#include <cstdio>
#include <random>
#include <vector>

static void put32(uint8_t* p, uint32_t value) {
    for (int i = 0; i < 4; ++i) p[i] = value >> (i * 8);
}

static void storageTests() {
    {
        uint16_t out[storage::TextLimit];
        auto read = [&](const char* src, int length, int expected, int block) {
            int offset = 0;
            return storage::smallText(out, expected, [&](char* dest, int n) {
                int take = std::min(std::min(n, block), length - offset);
                if (take > 0) memcpy(dest, src + offset, size_t(take));
                offset += take;
                return take;
            });
        };
        std::vector<char> ascii(storage::TextLimit, 'a');
        for (int step : {1, 3, 4096, storage::TextLimit}) {
            for (int i = 0; i < storage::TextLimit; ++i) ascii[i] = char(1 + i % 126);
            assert(read(ascii.data(),storage::TextLimit,storage::TextLimit,step) == storage::TextLimit);
            for (int i = 0; i < storage::TextLimit; ++i) assert(out[i] == uint16_t(ascii[i]));
            const char mixed[] = "A\0я🎬季";
            constexpr int bytes = sizeof(mixed)-1;
            assert(read(mixed,bytes,bytes,step) == 6);
            assert(out[0] == 'A' && out[1] == 0 && out[2] == 0x44f && out[3] == 0xd83c
                    && out[4] == 0xdfac && out[5] == 0x5b63);
            assert(read(mixed,bytes,bytes-1,step) == -1 && read(mixed,bytes-1,bytes,step) == -1);
            assert(read(mixed,bytes-1,bytes-1,step) == -1);
        }
        assert(read("a",1,0,1) == -1 && read("a",1,storage::TextLimit+1,1) == -1);
        assert(storage::smallText(out,1,[](char*,int n) { return n + 1; }) == -1);
        assert(storage::smallText(out,1,[](char*,int) { return -1; }) == -1);
    }
    int32_t pages[directory::History] = {};
    assert(directory::evict(pages,directory::History,0)==1);
    assert(directory::evict(pages,0,INT32_MAX)==0);
    pages[0] = 1300;
    pages[1] = 500;
    pages[2] = 700;
    assert(directory::evict(pages,3,500)==0);
    assert(directory::evict(pages,3,501)==1);
    assert(directory::evict(pages,3,1801)==2);
    assert(directory::evict(pages,3,INT32_MAX)==3);
    assert(directory::window(0,0,1)==0 && directory::window(12,-1,10)==0);
    assert(directory::window(96,0,14)==28 && directory::window(96,14,14)==42);
    assert(directory::window(INT32_MAX,INT32_MAX-1,INT32_MAX)==INT32_MAX);
    {
        directory::Batch batch;
        assert(!batch.add("\xf1\x80",2,false,0));
        assert(batch.add("x.png",5,false,1));
        assert(batch.add("X.png",5,false,2));
        assert(batch.add("Z",1,true,0));
        assert(batch.add("ё.APK",6,false,3));
        assert(batch.ordered && batch.count==4);
        batch.sort(false);
        assert(batch.rows[0].folder && batch.rows[1].bytes==2 && batch.rows[2].bytes==1);
        assert(batch.rows[1].kind==1 && batch.rows[3].kind==2);
        batch.sort(true);
        assert(batch.rows[1].bytes==1 && batch.rows[2].bytes==2);
        assert(batch.add("🎬",4,false,0) && !batch.ordered);
        assert(batch.names[batch.units-2]==0xd83c && batch.names[batch.units-1]==0xdfac);
        {
            directory::Matches matches(batch,true);
            assert(matches && matches.previous(0)==-1 && matches.previous(batch.count)==-1);
            matches.bind(batch.names+batch.rows[2].offset,batch.rows[2].length,81);
            matches.bind(batch.names+batch.rows[4].offset,batch.rows[4].length,4095);
            assert(matches.previous(2)==81 && matches.previous(4)==4095 && matches.previous(1)==-1);
        }
        {
            directory::Batch keys;
            assert(keys.add("Aa",2,false,0) && keys.add("BB",2,false,0));
            directory::Matches collision(keys,true);
            collision.bind(keys.names+2,2,0);
            collision.bind(keys.names,2,1);
            assert(collision.previous(0)==1 && collision.previous(1)==0);
            directory::Matches first(keys,false);
            assert(!first && first.previous(0)==-1);
        }
        for (int i=batch.count; i<directory::Batch::MaxRows; ++i) assert(batch.add("a",1,false,i));
        assert(!batch.fits(1) && !batch.add("x",1,false,0));
        batch.next();
        assert(!batch.ordered && batch.count==0 && batch.units==0);
        char longName[1024];
        memset(longName,'a',sizeof(longName));
        for (int i=0; i<128; ++i) assert(batch.add(longName,1024,false,i));
        assert(!batch.fits(1));
    }
    walls::Deck deck;
    assert(!deck.add(nullptr, "\xff.jpg"));
    assert(!deck.add("bad\xed\xa0\x80", "test.png"));
    assert(!deck.add(nullptr, "\xef\xbf\xbd.png"));
    assert(!deck.add(nullptr, "\xf0\x90"));
    assert(deck.add(nullptr, "a.jpeg") && deck.add("abc", "a.jpeg"));
    int before = deck.size;
    assert(deck.add("abc", "b.jpeg") && deck.size == before + 10);
    assert(deck.add("abc2", "b.jpeg") && deck.size == before + 10 + 15);
    for (int i = 4; i < walls::Deck::MaxImages; ++i) assert(deck.add("картинки", "b.jpeg"));
    assert(!deck.add("abc", "limit.png"));
    walls::shuffle(deck.order, deck.count, UINT64_MAX, -1);
    for (int i = 0; i < deck.count; ++i) {
        int offset = deck.order[i];
        assert(offset >= 0 && offset + 4 + deck.data[offset + 3] <= deck.size);
    }
    std::vector<uint8_t> bytes(200013), result(bytes.size());
    for (size_t i = 0; i < bytes.size(); ++i) bytes[i] = uint8_t(i * 17);
    auto src = std::tmpfile(), dst = std::tmpfile();
    assert(src && dst);
    int in = fileno(src), out = fileno(dst);
    assert(write(in, bytes.data(), bytes.size()) == ssize_t(bytes.size()));
    auto copy = [&](int64_t expected, bool cancel) {
        assert(lseek(in, 0, SEEK_SET) == 0 && lseek(out, 0, SEEK_SET) == 0);
        int last = -1;
        auto status = storage::copy(in, out, expected, [&](int pct) {
            assert(pct > last && pct <= 100);
            last = pct;
            return !cancel;
        });
        if (status == storage::Complete) assert(last == 100);
        return status;
    };
    assert(copy(bytes.size(), false) == storage::Complete);
    assert(lseek(out, 0, SEEK_SET) == 0);
    assert(read(out, result.data(), result.size()) == ssize_t(bytes.size()) && result == bytes);
    assert(copy(bytes.size(), true) == storage::Cancelled);
    assert(lseek(out, 0, SEEK_CUR) == 65536);
    assert(copy(bytes.size() + 1, false) == storage::Changed);
    assert(copy(bytes.size() - 1, false) == storage::Changed);
    const uint8_t boundary[] = {'a','b','a','b','a','b','c'};
    std::fill(bytes.begin(), bytes.end(), 'a');
    for (int at : {0, 16378, 16383, 16384, 32768, 200006}) {
        memcpy(bytes.data() + at, boundary, sizeof(boundary));
        assert(pwrite(in, bytes.data(), bytes.size(), 0) == ssize_t(bytes.size()));
        assert(storage::find(in, 0, bytes.size(), boundary, 7) == at);
        assert(storage::find(in, at + 1, bytes.size(), boundary, 7) == -1);
        assert(storage::find(in, at, at + 6, boundary, 7) == -1);
        assert(lseek(out, 0, SEEK_SET) == 0);
        assert(storage::extract(in, out, 1, bytes.size()));
        assert(pread(out, result.data(), result.size() - 1, 0) == ssize_t(result.size() - 1));
        assert(!memcmp(bytes.data() + 1, result.data(), result.size() - 1));
        std::fill(bytes.begin() + at, bytes.begin() + at + 7, 'a');
    }
    assert(!storage::extract(in, out, 1, bytes.size() + 1));
    assert(!storage::extract(in, out, -1, 0));
    assert(storage::find(in, 0, bytes.size(), boundary, 0) == -2);
    assert(storage::find(in, 0, bytes.size(), boundary, 4097) == -2);
    assert(storage::find(in, bytes.size(), bytes.size() + 1, boundary, 7) == -2);
    std::fclose(src);
    std::fclose(dst);
}

static void forecastTests() {
    constexpr char16_t sample[] = uR"({"days":[{"code":3,"date":"2026-11-30","min":-2,"max":8,"rain":70}],"place":"\u1234","temp":-15,"feels":-25,"day":false,"code":95,"windUnit":"km\/h","wind":0,"source":"met","fetchedAt":1234567890123,"humidity":87,"hours":[{"temp":-12,"code":61,"day":true,"t":121}]})";
    uint16_t raw[sizeof(sample) / sizeof(char16_t)];
    memcpy(raw, sample, sizeof(raw));
    constexpr int size = sizeof(sample) / sizeof(char16_t) - 1;
    uint16_t date[] = {'2','0','2','6','-','1','1','-','3','0'};
    text::View today{date,10};
    forecast::Reader r({raw, size});
    assert(r.read(120, today));
    assert(r.data[forecast::High] == 8 && r.data[forecast::Low] == -15);
    assert(r.data[forecast::HourCount] == 1 && r.data[forecast::DayCount] == 1);
    assert(r.data[forecast::HeaderSize + 2] == 95 && r.data[forecast::HeaderSize + 3] == 0);
    assert(r.labels[0].data[0] == 0x1234 && r.labels[2].at(0, "km/h"));
    for (int i = 0; i < size; ++i) {
        assert(!forecast::Reader({raw, i}).read(0, today));
        uint16_t save = raw[i];
        for (int j = 0; j <= 127; ++j) {
            raw[i] = uint16_t(j);
            (void)forecast::Reader({raw, size}).read(0, today);
        }
        raw[i] = save;
    }
    int64_t times[3 * forecast::MaxSamples]{};
    int32_t out[4 * forecast::MaxGroups];
    assert(forecast::group(times, forecast::MaxSamples + 1, out) == -1);
    for (int i = 0; i < forecast::MaxSamples; ++i) {
        times[3*i] = 1700000000000LL + i * 3600000LL;
        times[3*i + 2] = (i & 1) ? INT64_MAX : INT64_MIN;
    }
    assert(forecast::group(times, forecast::MaxSamples, out) == 12);
    for (int i = 0; i <= 32; ++i) times[3*i] = (i + 1) * 86400000LL;
    assert(forecast::group(times, 32, out) == 32 && forecast::group(times, 33, out) == -1);
    times[0] = INT64_MAX;
    assert(forecast::group(times, 1, out) == -1);
}

static void shelfTests() {
    assert(shelf::mix(-1, 5, false) == -1);
    assert(shelf::mix(32, 1, true) == -1);
    assert(shelf::mix(32, 0, true) == ((int64_t(32)<<32) | UINT32_MAX));
    assert(shelf::mix(3, 2, true) == ((int64_t(5)<<32) | 21));
    assert(shelf::mix(INT32_MAX, INT32_MAX, false) == ((int64_t(24)<<32) | 63));
    assert(home::carousel(INT32_MAX-1, INT32_MAX, 1, false, true, false) == 0);
    assert(home::carousel(0, 1, 1, true, true, false) == home::Remove);
    assert(home::carousel(0, 1, -1, true, true, true) == home::Resume);
    const char16_t sample[] = uR"([{"title":"A\u1234B\n","overview":"\t","id":-2147483648,"providerId":-1,"rating":9.376,"pub":1234567890123},{"logo":"abc"}])";
    uint16_t text[sizeof(sample) / sizeof(char16_t)];
    memcpy(text, sample, sizeof(text));
    int size = int(sizeof(text) / sizeof(uint16_t)) - 1;
    int rows = 0;
    shelf::Trends trends;
    assert(trends.read({text, size}) && trends.count == 1 && trends.titles[0].data[1] == 0x1234);
    assert(!trends.read({text, size-1}));
    assert(shelf::Reader({text, size}).read([&](const shelf::Item& item) {
        if (rows++ == 0) {
            assert(item.fields[shelf::Title].size == 4 && item.fields[shelf::Title].data[1] == 0x1234);
            assert(item.fields[shelf::Overview].size == 1 && item.fields[shelf::Overview].data[0] == '\t');
            assert(item.id == INT32_MIN && item.rating == 9.376 && item.provider == -1);
            assert(item.published == 1234567890123);
        } else assert(item.fields[shelf::Logo].at(0, "abc"));
        return true;
    }));
    assert(rows == 2);
    for (int i = 0; i < size; ++i) {
        auto accept = [](const shelf::Item&) { return true; };
        assert(!shelf::Reader({text, i}).read(accept));
        uint16_t save = text[i];
        for (int j = 0; j < 128; ++j) {
            text[i] = uint16_t(j);
            (void)shelf::Reader({text, size}).read(accept);
        }
        text[i] = save;
    }
}

static bool checkWeather(text::View v, int source, bool f) {
    weather::Reader data(v,f,1710028800000LL);
    if (!data.read(source)) return false;
    assert(data.values[weather::Hours] >= 0 && data.values[weather::Hours] <= weather::MaxHours);
    assert(data.values[weather::Days] >= 0 && data.values[weather::Days] <= weather::MaxDays);
    assert(data.values[weather::Samples] >= 0 && data.values[weather::Samples] <= forecast::MaxSamples);
    for (int i = 0; i <= data.values[weather::Days]; ++i) {
        auto s = data.labels[i];
        assert(i == 0 || s.size == 10);
        if (s.size) {
            volatile uint16_t last = s.data[s.size-1];
            (void)last;
        }
    }
    return true;
}

static void checkFeed(text::View v) {
    feeds::Genres table(v);
    if (table.read()) {
        uint16_t output[feeds::GenreName];
        assert(table.count >= 0 && table.count <= feeds::MaxGenres);
        for (int i = 0; i < table.count; ++i) {
            auto name = table.label(i, output);
            assert(name.size >= 0 && name.size <= feeds::GenreName);
            for (int j = 0; j < i; ++j) assert(table.ids[j] != table.ids[i]);
            if (name.size) {
                volatile uint16_t tail = name.data[name.size - 1];
                (void)tail;
            }
        }
    }
    for (bool catalog : {false,true}) {
        int titles = 0, offers = 0;
        auto touch = [](text::View s) {
            if (s.size) {
                volatile uint16_t last = s.data[s.size-1];
                (void)last;
            }
        };
        (void)feeds::Reader(v).titles(catalog,true,[&](const feeds::Card& row,bool tv) {
            ++titles;
            assert(row.eligible && titles <= (catalog ? 10 : 20) && (!catalog || tv));
            offers = 0;
            for (auto s : row.fields) touch(s);
            return true;
        },[&](const feeds::Offer& entry) {
            ++offers;
            assert(!catalog && titles && offers <= 128);
            for (auto s : entry.fields) touch(s);
            return true;
        });
    }
    const uint16_t tech[] = {'a','b'};
    const int32_t ids[] = {1,2,0x616374}, pools[] = {0,2,20};
    for (int source = 0; source < 3; ++source) {
        int emitted = 0;
        int size = feeds::Reader(v).read({source,true,{tech,2},ids,3},pools,3,11,
                [&](int index,const feeds::Card& row) {
            assert(index >= 0 && index < 20 && row.eligible && row.fields[feeds::Backdrop].data);
            assert(row.genres[0] < 3 && row.genres[1] < 3);
            for (auto field : row.fields) if (field.size) {
                volatile uint16_t last = field.data[field.size-1];
                (void)last;
            }
            ++emitted;
            return true;
        });
        assert(size < 0 ? emitted == 0 : size <= 20 && emitted == std::min(size,3));
    }
    text::View path{};
    feeds::Reader logos(v);
    if (logos.logo(path) && path.size) {
        volatile uint16_t last = path.data[path.size-1];
        (void)last;
    }
}

static void checkCloud(text::View v) {
    const uint16_t palette[] = {0xd83d,0xde00,0xd83d,0xde01,0xd83d,0xde02};
    const uint16_t who[] = {'p','2'};
    viewers::Directory people(v);
    if (people.read({who, 2}, {palette, 6})) {
        assert(people.count > 0 && people.selected >= 0 && people.selected < people.count);
        for (int i = 0; i < people.count; ++i) {
            auto& p = people.people[i];
            assert(p.emoji.size && p.emoji.data);
            for (text::View s : {p.id,p.name,p.emoji}) {
                if (!s.size) continue;
                volatile uint16_t last = s.data[s.size-1];
                (void)last;
            }
        }
    }
    uint16_t letters[3];
    int size = viewers::initials(v,letters);
    assert(size == -1 || (size >= 1 && size <= 3));
    auto emit = [](const cloud::Row& r) {
        for (text::View s : r.text) {
            if (!s.size) continue;
            assert(s.data);
            volatile uint16_t last = s.data[s.size - 1];
            (void)last;
        }
        return true;
    };
    (void)cloud::Reader(v).progress(5, 60000, .9, emit);
    (void)cloud::Reader(v).cached(emit);
    for (bool saved : {true,false}) {
        cache::Writer profiles;
        int count = 0, last = 0;
        (void)cloud::Profiles(v).read(saved,profiles,[&](int id, text::View name) {
            assert(saved || (last <= id && id >= 1 && id <= 6));
            last = id;
            assert(++count <= 6 && name.size >= 0);
            if (name.size) {
                volatile uint16_t end = name.data[name.size - 1];
                (void)end;
            }
            return true;
        });
    }
    (void)stremio::Reader(v).items(5,emit);
    (void)stremio::Reader(v).latest(60,[](int i, text::View id) {
        assert(i >= 0 && i < 60 && id.size >= 0);
        return true;
    });
    const uint16_t key[] = {'t','t'};
    const text::View keys[] = {{key, 2}, {key, 1}};
    (void)cloud::merge(v, keys, 2, [&](int i, auto use) {
        return use(i % 3 == 2 ? text::View{} : keys[0]);
    }, [](text::View result) {
        assert(result.size > 0 && result.size <= cloud::MaxChars);
        return true;
    });
    for (bool meta : {true,false})
        (void)cloud::Reader(v).titles(meta, keys, 2, [](int i, text::View title, text::View poster) {
            assert(i >= 0 && i < 2);
            return title.size >= 0 && poster.size >= 0;
        });
}

static void checkPreferences(text::View view, text::View key, int run) {
    int n = view.size;
    int rows[checklist::Slots];
    int consumed = checklist::read(view, run%2, rows);
    assert(consumed >= 0 && consumed <= n && rows[0]>=0 && rows[0]<=checklist::Rows);
    for (int i=0; i<rows[0]; ++i) {
        int* r = rows+1+i*checklist::Stride;
        assert(r[0]>=checklist::Heading && r[0]<=checklist::Optional);
        assert(r[1]>=0 && r[2]>=0 && r[1]+r[2]<=consumed);
        assert(r[3]>=0 && r[4]>=0 && r[3]+r[4]<=consumed);
    }
    catalog::Writer edit(run%6,key,{view.data+1,n-1});
    for (int i=0; i<10; ++i)
        if (!edit.add(i==3 ? key : view)) break;
    int shift = run%11==0 ? INT32_MAX : run%13==0 ? INT32_MIN : run%12-4;
    if (edit.finish(shift)) assert(edit.size>=0 && edit.size<=catalog::Writer::Capacity);
    catalog::Writer move(catalog::Apps,{},{});
    move.size = view.size;
    memcpy(move.data, view.data, view.size*sizeof(uint16_t));
    if (move.relocate(2,run%2,1-run%2)) {
        assert(move.size==view.size);
        assert(move.relocate(2,1-run%2,run%2));
        assert(!memcmp(move.data,view.data,view.size*sizeof(uint16_t)));
    }
    catalog::SceneTable table;
    int indices[catalog::SceneTable::Limit];
    int count = table.resolve(view,view,run%2 ? key : text::View{},0,indices);
    assert(count >= -1 && count <= catalog::SceneTable::Limit);
    for (int j=0; j<count; ++j) assert(indices[j]>=0 && indices[j]<table.count);
}

static void playbackTests() {
    {
        const uint16_t id[] = {'i','d'};
        const uint16_t path[] = {'x','\\',' ',0xd83c,0xdfac,'.','M','p','4',' '};
        presentation::UploadName result;
        assert(result.make({id,2}, {path,10}));
        assert(!strcmp(result.display, "_.Mp4") && !strcmp(result.stored, "id.Mp4"));
        assert(!strcmp(result.type, "video/mp4"));
        assert(!result.make({path,10}, {id,2}));
        constexpr char line[] = "Content-Disposition: form-data; name=\"one\";filename=\"two\"";
        uint16_t input[sizeof(line)];
        for (size_t i = 0; i < sizeof(line); ++i) input[i] = line[i];
        uint64_t spans = presentation::Disposition::fields({input,int(sizeof(line)-1)});
        assert((spans & 65535) == 3 && ((spans >> 32) & 65535) == 3);
    }
    const uint16_t label[] = {'a', '"', '\n', '/', 0xd83c, 0xdfac};
    const text::View id{label, 6};
    auto get = [&](int i, auto use) { return use(i % 3 == 0 ? id : text::View{}); };
    int32_t rows[] = {slides::Video,0,40,5,0, slides::Web,-1,3,301,-1};
    cards::File play, media, status;
    assert(presentation::playback(status, true, -1, 5, get) && status.size > 20);
    assert(presentation::playlist(play, rows, 2, get, id, id, INT64_MIN, INT64_MAX, true, false));
    const int64_t numbers[] = {INT64_MAX,INT64_MIN};
    assert(presentation::media(media, numbers, 1, true, get) && media.data[0] == ',');
    assert(!presentation::media(media, numbers, presentation::MediaLimit + 1, false, get));
    assert(slides::validate(rows, 2, get));
    assert(rows[0] == slides::Media);
    assert(rows[1] == (slides::Duplicate | slides::Duration | slides::Order |
                       slides::Url | slides::Speed | slides::Pause));
    constexpr char sample[] = "{\"y\":2.5,\"max\":10,\"viewport\":10,\"moved\":false,\"done\":false}";
    uint16_t json[sizeof(sample)];
    for (size_t i = 0; i < sizeof(sample); ++i) json[i] = sample[i];
    double state[page_scroll::Size] = {1,0,0};
    const int len = int(sizeof(sample)) - 1;
    for (int n = 0; n < len; ++n) {
        assert(page_scroll::Reply({json,n}).step(state, 30, 2) == page_scroll::Fallback);
        assert(state[0] == 1 && state[1] == 0 && state[2] == 0);
    }
    assert(page_scroll::Reply({json,len}).step(state, 30, 2) == 2000);
    assert(state[0] == 11 && state[1] == 2.5 && state[2] == 0);
    for (int i = 1; i < 12; ++i) assert(page_scroll::Reply({json,len}).step(state, 30, 0) == 80);
    assert(page_scroll::Reply({json,len}).step(state, 30, 0) == ~int64_t(0));
}

static void presentationTests() {
    char cssText[] = "p{}@layer foo;@layer a{b{}@layer c {d{}}}e{}";
    constexpr char wanted[] = "p{}b{}d{}e{}";
    assert(css::unwrap(cssText, sizeof(cssText)-1) == int(sizeof(wanted)-1));
    assert(!memcmp(cssText,wanted,sizeof(wanted)-1));
    char partial[] = "abc@layer { /* broken";
    assert(css::unwrap(partial, sizeof(partial)-1) == int(sizeof(partial)-1));
    const uint16_t name[] = {'a','/',0x041b,'\\','"'};
    text::View id{name, 5};
    int32_t input[] = {slides::Enabled | slides::Web | slides::Cover,25,55,3,INT32_MIN};
    cache::Writer out;
    auto getter = [&](int i, auto use) { return use(i == 1 ? text::View{} : id); };
    assert(slides::write(out,input,1,getter));
    int count = 0;
    auto visit = [&](const slides::Slide& row) {
        ++count;
        return !memcmp(row.values,input,sizeof(input)) && row.labels[0].at(0,id) &&
               !row.labels[1].data && row.labels[2].at(0,id);
    };
    assert(slides::Reader({out.data,out.size}).read(visit));
    assert(count == 1);
    assert(!slides::Reader({out.data,out.size-1}).read(visit));
    input[0] |= slides::Video;
    assert(!slides::write(out,input,1,getter));
    constexpr char sample[] = "{\"results\":[{\"name\":\"A\",\"admin1\":\"B\",\"country\":\"C\","
                              "\"latitude\":-12.75,\"longitude\":0}]}";
    uint16_t json[sizeof(sample)];
    for (size_t i = 0; i < sizeof(sample); ++i) json[i] = sample[i];
    places::Reader reader({json,int(sizeof(sample)-1)});
    uint16_t tmp[places::Detail];
    assert(reader.read() && reader.count == 1);
    assert(reader.detail(0,tmp).at(0,"B, C"));
    assert(reader.values[0] == -12.75 && reader.values[1] == 0);
}

static void cardTests() {
    presentationTests();
    const uint16_t src[] = {' ', '{','"','a','"',':','{','}', ' ', '}','\n'};
    const uint16_t labels[] = {'a','b'};
    text::View keys[] = {{labels+1,1},{labels,1}};
    auto get = [&](int i, auto use) {
        return use(i % 3 == 2 ? text::View{} : keys[i/3]);
    };
    auto check = [](text::View result) {
        return result.at(0," {\"a\":{\"t\":\"a\"} ,\"b\":{\"t\":\"b\"}}\n");
    };
    assert(cloud::merge({src,11}, keys, 2, get, check));
    assert(!cloud::merge({src,9}, keys, 2, get, check));
    keys[0] = keys[1];
    assert(!cloud::merge({src,11}, keys, 2, get, check));
    const uint16_t rating[] = {'-','3','.','2','E','-','7'};
    const uint16_t title[] = {0,0xd83d,0xdcfa,0x0410,'/'};
    const int64_t values[] = {INT64_MIN,INT64_MAX,0,1,2,1};
    auto label = [&](int index, auto use) {
        if (index == 7) return use(text::View{rating,7});
        return use(index%2 ? text::View{title,5} : text::View{});
    };
    cards::File file;
    assert(file.shelf(values,1,label) && file.size > 70 && file.data[0]=='[' && file.data[file.size-1]==']');
    cache::Writer writer;
    assert(cards::cloud(writer,values,1,label) && writer.data[0]=='[' && writer.data[writer.size-1]==']');
    assert(!cards::cloud(writer,values,65,label));
    writer.size=0;
    const int colors[]={INT32_MIN,0,INT32_MAX};
    assert(cards::profiles(writer,colors,3,label));
    assert(writer.data[0]=='[' && writer.data[writer.size-1]==']');
    assert(!cards::profiles(writer,colors,4,label));
    while (file.size < cards::File::Limit) assert(file.put('x'));
    assert(!file.put('x'));
    for (int i=0;i<=7;++i) {
        writer.size = 0;
        cards::Object row{writer};
        assert(row.rating({rating,i})==(i==2 || i==4 || i==7));
    }
}

static void qrTests() {
    qr_link::Matrix matrix;
    uint16_t link[qr_link::MaxLength+1] = {'h','t','t','p',':','/','/'};
    assert(!matrix.encode(nullptr, 8));
    assert(!matrix.encode(link, 6));
    assert(!matrix.encode(link, qr_link::MaxLength+1));
    std::mt19937 random(878);
    int profile = 0;
    for (int n = 7; n <= qr_link::MaxLength; ++n) {
        if (n > qr_link::Profiles[profile].capacity) ++profile;
        if (n > 106 && n != qr_link::Profiles[profile].capacity &&
            n != qr_link::Profiles[profile-1].capacity+1) continue;
        for (int i = 7; i < n; ++i) link[i] = 32 + random()%95;
        int side = matrix.encode(link, n);
        assert(side == qr_link::Profiles[profile].side);
        for (int i = 0; i < side*side; ++i) assert(matrix.cells[i] <= 1);
        assert(matrix.cells[0] && matrix.cells[side-1] && matrix.cells[side*(side-1)]);
    }
    link[7] = 256;
    assert(matrix.encode(link, 8) == 21);
    assert(!matrix.encode(link, qr_link::MaxLength));
    link[7] = 0xd800;
    assert(!matrix.encode(link, 8));
}

static void receiveTests() {
    uint16_t raw[receive::EncodedName]{}, name[receive::NameBytes];
    for (int i=0; i<receive::EncodedName; i+=3) {
        raw[i]='%';
        raw[i+1]='4';
        raw[i+2]='1';
    }
    assert(receive::offerName(raw, receive::EncodedName, nullptr, 0, name) == receive::NameBytes);
    assert(receive::offerName(raw, receive::EncodedName-1, nullptr, 0, name) < 0);
    assert(receive::offerName(raw, receive::EncodedName+1, nullptr, 0, name) < 0);
    assert(receive::offerName(raw, receive::EncodedName, raw, 3, name) < 0);
    assert(receive::offerName(raw, 3, raw, 3, name) == 3 && name[1] == '.');
    raw[1]='F';
    raw[2]='F';
    assert(receive::offerName(raw, 3, nullptr, 0, name) < 0);
    const char sample[] = "POST /path HTTP/1.1\r\nHost: test\r\nother: test\r\nX-file-size: 123\r\n\r\n";
    auto data = reinterpret_cast<const uint8_t*>(sample);
    int length = int(sizeof(sample))-1;
    int32_t fields[receive::Slots];
    int32_t cursor = 0, start = 0;
    for (int i=0;i<=length;++i) {
        int end = receive::end(data,i,cursor,start);
        assert(end == (i==length ? length : 0));
        assert(receive::fields(data,i,fields) == (i==length));
    }
    assert(fields[0] == 4 && (fields[1]&65535)==5 && (fields[2]&65535)==4 &&
           fields[6]==-1 && (fields[7]&65535)==3);
    const char wire[] = "1;name=value\r\nx\r\n3\r\ny\0z\r\n0\r\n\r\n";
    uint8_t fragment[sizeof(wire)];
    for (int step=1;step<int(sizeof(wire));++step) {
        receive::Chunks c{};
        int written = 0;
        for (int i=0;i<int(sizeof(wire))-1;i+=step) {
            int n = std::min(step,int(sizeof(wire))-1-i);
            memcpy(fragment,wire+i,n);
            int count = c.decode(fragment,n);
            assert(count >= 0 && written+count <= 4 && !memcmp(fragment,&"xy\0z"[written],count));
            written += count;
        }
        assert(c.phase==receive::Done && written==4);
    }
    for (int i=0;i<int(sizeof(wire))-1;++i) {
        for (int ch=0;ch<256;++ch) {
            memcpy(fragment,wire,sizeof(wire));
            fragment[i] = uint8_t(ch);
            receive::Chunks c{};
            int n = c.decode(fragment,sizeof(wire)-1);
            assert(n >= -1 && n < int(sizeof(wire)));
        }
    }
}

static void dumpTests() {
    const char audio[]="Audio event log: volume changes\r\n"
            "A adjustSuggestedStreamVolume from android/WindowManager\n"
            "B adjustSuggestedStreamVolume from android/WindowManager\r"
            "C adjustSuggestedStreamVolume from android/WindowManager\r\n"
            "Events log: end\nD adjustSuggestedStreamVolume from android/WindowManager\n";
    const char key[]="KeyDowns: 0 keys\nKeyDowns: 2";
    auto feed=[](remote::Dump& dump,bool keys,const char* src,int size,int step) {
        int offset = 0;
        return dump.read(keys,[&](uint8_t* out, int capacity) {
            int n = std::min(size-offset,std::min(step,capacity));
            if (n) memcpy(out,src+offset,n);
            offset += n;
            return n;
        });
    };
    for (int stride=1; stride<=int(sizeof(audio)); ++stride) {
        remote::Dump logs, keys;
        assert(feed(logs,false,audio,sizeof(audio)-1,stride) == 1);
        assert(!logs.prefix && logs.lines[logs.next].bytes[0]=='B' &&
               logs.lines[logs.next^1].bytes[0]=='C');
        assert(feed(keys,true,key,sizeof(key)-1,stride)==1 && !keys.prefix);
    }
    remote::Dump failed;
    assert(failed.read(false,[](uint8_t*,int){ return -1; }) == -2);
    assert(failed.read(true,[](uint8_t*,int capacity){ return capacity+1; }) == -2);
    std::vector<char> large(remote::Dump::Block+2,'x');
    for (int stride : {1,15,512,8192}) {
        remote::Dump longLine;
        assert(feed(longLine,false,large.data(),int(large.size()),stride)==0);
        assert(longLine.prefix==remote::Dump::Block &&
               !memcmp(longLine.data,large.data(),longLine.prefix));
    }
}

static void appLayoutTests() {
    captions::Line line;
    assert(line.remaining(INT32_MAX));
    assert(line.news(INT64_MAX, 1));
    assert(line.ram(1, 0, 1073741824));
    assert(!line.rating(6.25, false));
    line.size = captions::Line::Capacity - 2;
    assert(!line.rating(8.1, true));
    int plan[menu::Capacity];
    for (int flags = 0; flags < 256; ++flags) {
        int n = menu::apps(plan, flags);
        assert(n > 1 && n <= menu::Capacity && plan[0] > 0 && plan[0] < n);
        if (n != plan[0] + 1) assert(plan[2] == menu::More);
    }
    int32_t cells[home::MoveSlots];
    assert(home::replacements(cells, 12, 0, 13, 12) == 13 && cells[1] == 12);
    assert(home::replacements(cells, INT32_MIN, INT32_MAX, 1, 1) == 0);
    assert(home::replacements(cells, INT32_MAX-2, INT32_MAX-1, INT32_MAX, 12) == 2);
    int32_t positions[] = {INT32_MIN,0, 0,1,80, -1,200,40};
    home::reflow(positions,1,2,100,60);
    assert(positions[2] == 2 && positions[3] == INT32_MAX && positions[5] == 0);
}

static void archiveTests() {
    cache::Writer out;
    out.raw("{\"format\":\"tvos-home-backup\",\"version\":1,\"timestamp\":123,\"prefs\":{\"test\":{");
    const uint16_t sample[] = {'a','/',0x041b,'\\','"'};
    const uint16_t number[] = {'-','1','.','3','E','7'};
    const int64_t rows[] = {3,INT64_MIN, 4,0, 6,1};
    auto get = [&](int i, auto use) {
        if (i == 2) return use(text::View{number,6});
        return use(text::View{sample, i == 4 ? 5 : i + 1});
    };
    assert(settings_archive::write(out, rows, 3, 5, get));
    out.raw("}}}");
    int count = 0;
    auto visit = [&](settings_archive::Type tag, text::View, int64_t value, text::View label) {
        ++count;
        if (tag == settings_archive::Long) return value == INT64_MIN;
        if (tag == settings_archive::Member) return label.size == 5 && label.at(0, {sample,5});
        return true;
    };
    assert(settings_archive::Reader({out.data, out.size}).read(visit) && count == 5);
    for (int i = 0; i < out.size; ++i)
        assert(!settings_archive::Reader({out.data, i}).read(visit));
    out.size = 0;
    assert(!settings_archive::write(out, rows, 3, 4, get));
    out.size = cache::Capacity - 1;
    assert(!settings_archive::write(out, rows, 3, 5, get));
}

static void airplayClockTest() {
    using namespace airplay;
    for (int mode : {Interactive, Automatic, Smooth}) {
        int64_t state[Slots]{};
        int64_t prev = 0, last = 0;
        int pauses = 0;
        // 60 Hz with a 90 ms interruption every 32 frames, then a
        // well-behaved path. Bursts preserve sender order and timestamps.
        for (int i = 0; i < 720; ++i) {
            int64_t pts = int64_t(i) * 16667;
            int64_t now = 9000000 + pts;
            if (i >= 32 && i < 384 && i % 32 < 6)
                now += 90000 - (i % 32) * 16000;
            int64_t delay = schedule(state, 1700000000000000LL + pts, now, mode, 0);
            assert(delay >= 0 && delay <= 100000);
            if (mode == Interactive || i == 0 || (mode == Automatic && i < 64)) assert(!delay);
            int64_t due = now + delay;
            assert(due >= prev);
            if (i && due - prev > 70000) ++pauses;
            prev = due;
            if (i == 300 && mode != Interactive) assert(delay >= 80000);
            last = delay;
        }
        assert(pauses == (mode == Interactive ? 11 : mode == Automatic ? 2 : 0));
        assert(mode == Smooth ? last == 95000 : last == 0);
    }
    int64_t s[Slots]{};
    for (int i = 0; i < 150; ++i) {
        int64_t t = i * 16667;
        if (i >= 32 && i % 32 < 6) t += 90000 - (i % 32) * 16000;
        assert(schedule(s, i * 16667, t, Automatic, 30) <= 50000);
    }
    assert(s[Reserve] == 50000);
    assert(schedule(s, s[Pts], s[Arrival], Automatic, 30) == s[Due]);
    assert(schedule(s, s[Pts] + 16667, s[Arrival] + 16667, Interactive, 0) == 0);
    assert(!schedule(s, 0, 100, Smooth, 0));
    assert(schedule(s, 16667, 16767, Smooth, 0) > 0);
    assert(!schedule(s, 33334, 900000, Smooth, 0));
    assert(!schedule(s, INT64_MIN, INT64_MAX, Automatic, 0));
    assert(!schedule(s, INT64_MAX, INT64_MIN, Automatic, 0));
    assert(!schedule(s, 100, 1000, Automatic, 0));
    assert(!schedule(s, 0, 2000, Automatic, 0));
}

int main() {
    {
        for (int w : {498,884,1280,1440,1920,2340}) for (int h : {720,884,1080,1440}) {
            for (bool fill : {false,true}) {
                const auto q=airplay::fit(w,h,1920,1080,fill);
                const float sx=q.x*1920/w,sy=q.y*1080/h;
                assert(fabsf(sx-sy)<0.00001f);
                assert(q.y<=1.00001f);
                if (!fill) assert(q.x<=1.00001f);
                assert(fabsf(q.x-1)<.00001f || fabsf(q.y-1)<.00001f);
            }
        }
    }
    {
        int32_t out[2*tiles::Max]{};
        assert(tiles::layout(out, tiles::Dissolve, 512, 511, -1, 512) == 1023);
        assert(out[1022] == -513);
        assert(!tiles::layout(out, tiles::Extract, 512, 511, INT_MAX, 2));
        assert(!tiles::layout(out, tiles::Join, 513, 0, 1, 2));
        assert(!tiles::layout(out, tiles::Join, 1, 0, 0, 2));
        assert(tiles::next(INT_MAX, INT_MAX, 22) == INT_MAX);
        uint16_t names[] = {'a',':','x',13,10,'a','b',10,32,32};
        assert(tiles::running(names,10,names,1));
        assert(!tiles::running(names,10,names,2));
        assert(tiles::running(names,10,names+5,2));
        for (int i=0; i<10; ++i) tiles::running(names,i,names+5,2);
        const char sample[] = " Proc # 3: cch B/ /CAC trm: 0 2567:pkg.one/u0a73 (cch-act)\n";
        for (int len=1; len<int(sizeof sample); ++len) {
            int8_t row[sizeof sample];
            memcpy(row, sample, len);
            int n = tiles::extract(row, len, 0);
            assert(n == 0 || (n == 8 && memcmp(row,"pkg.one\n",8)==0));
        }
    }
    airplayClockTest();
    {
        int64_t frame[monitor::Count]{};
        monitor::sample(frame,1000,50,4,"cpu 40 20 30 10 10 0 0 0",10,0,150,200,1000,1000);
        assert(frame[monitor::Cpu]==-1 && frame[monitor::Down]==-1 && frame[monitor::Ram]==25);
        monitor::sample(frame,2000,1050,4,"cpu 60 20 50 60 20 0 0 0",2010,500,40,200,0,1000);
        assert(frame[monitor::Cpu]==40 && frame[monitor::LocalCpu]==25 && frame[monitor::Down]==2000);
        monitor::sample(frame,2000,100,0,nullptr,0,0,0,0,0,0);
        assert(frame[monitor::Cpu]==-1 && frame[monitor::LocalCpu]==-1 && frame[monitor::Down]==-1);
        assert(inspection::stale("tmp",0,8*inspection::Day)==-1);
        assert(inspection::stale("aPk",1,30*inspection::Day+1)==inspection::OldPackage);
        assert(!inspection::packageName("../bad") && inspection::packageName("org.example.app"));
        inspection::Bucket files;
        for(int i=0; i<1024; ++i) assert(files.record("file",i,"original"));
        assert(files.kept==inspection::Limit && files.count==1024 && files.rows[0].size==1023);
        assert(files.rows[files.kept-1].size==1024-inspection::Limit);
    }
    playbackTests();
    appLayoutTests();
    archiveTests();
    cardTests();
    qrTests();
    receiveTests();
    dumpTests();
    {
        cache::Writer w;
        w.number(INT64_MIN);
        assert(w.size==20 && (text::View{w.data,w.size}.at(0,"-9223372036854775808")));
        w.size = 0;
        std::vector<uint16_t> special(cache::Capacity,0);
        w.quote({special.data(),int(special.size())});
        assert(!w.ok());
        w.size = 0;
        int64_t values[cache::MaxValues]{};
        values[forecast::HourCount] = cache::MaxHours;
        values[forecast::DayCount] = cache::MaxDays;
        auto label = [](cache::Writer& out,int) { out.raw("\"2024-11-03\""); return out.ok(); };
        assert(!cache::forecastJson(w,values,cache::MaxValues-1,cache::MaxDays+3,label));
        assert(!cache::forecastJson(w,values,cache::MaxValues,cache::MaxDays+2,label));
        assert(cache::forecastJson(w,values,cache::MaxValues,cache::MaxDays+3,label));
        uint16_t date[] = {'2','0','2','4','-','1','1','-','0','3'};
        forecast::Reader reader({w.data,w.size});
        assert(reader.read(0,{date,10}));
        assert(reader.data[forecast::HourCount]==6 && reader.data[forecast::DayCount]==5);
        uint16_t list[] = {'[','"','A','b','"',',','"','D','D','"',']'};
        cache::Queries q({list,11});
        assert(q.read() && q.count==2);
        assert(cache::Queries::lengths({list,11})==0x0303);
        for (int i=0; i<11; ++i) assert(cache::Queries::lengths({list,i})==UINT64_MAX);
        uint16_t match[] = {'a','B'};
        w.size = 0;
        assert(q.prepend({match,2},w) && w.size==11 && w.data[2]=='a' && w.data[3]=='B');
    }
    assert(weather::rounded(-2.5) == -2 && weather::rounded(-2.50001) == -3);
    assert(weather::rounded(2.5) == 3 && weather::rounded(0.49999999999999994) == 0);
    int source = 0;
    for (auto input : {
            uR"({"current":{"temperature_2m":-2.5,"apparent_temperature":0,"weather_code":3},"daily":{"time":["2024-02-29"],"temperature_2m_max":[13],"temperature_2m_min":[-34],"precipitation_probability_max":[null],"weather_code":[1]},"hourly":{"temperature_2m":[-7.5],"weather_code":[2],"time":["2024-03-10T01:00"],"is_day":[0]}})",
            uR"({"properties":{"timeseries":[{"time":"2024-03-10T00:00:00Z","data":{"instant":{"details":{"air_temperature":-3.5,"wind_speed":2.2}},"next_1_hours":{"summary":{"symbol_code":"snow_night"}}}}]}})",
            uR"({"current_condition":[{"temp_C":"0","temp_F":"32"}],"weather":[{"date":"2024-03-10","maxtempF":"33","mintempF":"30","maxtempC":"1","mintempC":"-1","hourly":[{"time":"1200","tempC":"0","tempF":"32"}]}],"nearest_area":[{"areaName":[{"value":"A\u0430"}]}]})"}) {
        std::vector<uint16_t> data;
        while (*input) data.push_back(*input++);
        int len = int(data.size());
        for (bool f : {false,true}) assert(checkWeather({data.data(),len},source,f));
        for (int i = 0; i < len; ++i) {
            assert(!checkWeather({data.data(),i},source,false));
            uint16_t saved = data[i];
            for (int c : {0,9,32,34,44,45,46,47,48,58,69,91,92,93,123,125,65535}) {
                data[i] = uint16_t(c);
                checkWeather({data.data(),len},source,i%2);
            }
            data[i] = saved;
        }
        ++source;
    }
    for (auto input : {
            uR"({"data":{"popularTitles":{"edges":[{"node":{"offers":[{"package":{"clearName":" \u0041 with Ads","icon":null},"deeplinkURL":"\/s"}],"objectType":"SHOW","content":{"title":"T","genres":[{"translation":"X"}],"externalIds":{"imdbId":"tt2"}}}}]}}})",
            uR"({"data":{"popularTitles":{"edges":[{"node":{"id":"1","content":{"backdrops":[{"backdropUrl":"/title"}],"genres":[{"shortName":"act"}]},"offers":[{"package":{"technicalName":"ab"},"standardWebURL":"x"}]}}]}}})",
            uR"({"metas":[{"id":"ttA","background":"a","genres":["z",""],"releaseInfo":2026,"imdbRating":"8.32","name":"\u00fe","other":[true,null,{"k":-5.21e-7}]}]})",
            uR"({"genres":[{"id":1,"name":"A"},{"name":"Sci-Fi & Fantasy + Action & Adventure","id":-2},{"id":1,"name":"\u0410"}]})",
            uR"({"results":[{"name":"a","id":1,"backdrop_path":"x","vote_average":2.01,"genre_ids":[1,3,2],"first_air_date":"2001-03-04"}]})",
            uR"({"logos":[{"file_path":"\/l"},{"iso_639_1":"en","file_path":"\/ok"}]})"}) {
        std::vector<uint16_t> data;
        while (*input) data.push_back(*input++);
        int len = int(data.size());
        for (int i = 0; i <= len; ++i) checkFeed({data.data(),i});
        for (int i = 0; i < len; ++i) {
            uint16_t saved = data[i];
            for (int c : {0,9,32,34,44,45,46,47,48,58,69,91,92,93,123,125,65535}) {
                data[i] = uint16_t(c);
                checkFeed({data.data(),len});
            }
            data[i] = saved;
        }
    }
    for (auto input : {uR"([{"content_id":"\u0074t","video_id":"a\"","position":90000,"duration":600000},{"content_id":"tt","last_watched":10,"position":60000,"duration":900000}])",
                       uR"([{"content_id":"tt","name":"\u1234","poster":null}])",
                       uR"({"tt":{"p":"a\/b","t":"x"}})",
                       uR"({"result":[["a","2026-11-02T20:15:31.123Z"],["b",2]],"error":null})",
                       uR"({"result":[{"_id":"tt","state":{"timeOffset":1,"video_id":"tt:2:1"},"behaviorHints":{"isLive":false}}]})",
                       uR"([{"id":"tt","title":"abc","next":true,"at":-1}])",
                       uR"([{"id":"p1","name":"A\u0416"},{"id":"p2","name":"B","emoji":"\ud83d\ude00","color":-2},{"id":"p3","name":"C"}])"}) {
        std::vector<uint16_t> chars;
        while (*input) chars.push_back(*input++);
        int length = int(chars.size());
        for (int i = 0; i <= length; ++i) checkCloud({chars.data(),i});
        for (int i = 0; i < length; ++i) {
            auto saved = chars[i];
            for (int ch = 0; ch < 128; ++ch) {
                chars[i] = uint16_t(ch);
                checkCloud({chars.data(),length});
            }
            chars[i] = saved;
        }
    }
    forecastTests();
    shelfTests();
    int32_t fade[4 * scene::MaxLevels];
    for (int n = 3; n <= scene::MaxLevels; n++) {
        scene::fadePlan(fade, n, n);
        assert(fade[3] == n * 64 && fade[4] == n * 36);
        assert(fade[3*n - 3] == 1 && fade[3*n - 2] == 1);
        assert(fade[3*n - 1] == 255 && fade[4*n - 1] == 255);
    }
    storageTests();
    {
        uint16_t buf[watch::CaptionExtra];
        int n = watch::caption(buf, 0, INT32_MAX, INT32_MAX, INT64_MAX, true);
        assert(n == watch::CaptionExtra);
        const char16_t expected[] = u"S2147483647 · E2147483647 · 9223372036854775807";
        assert(sizeof(expected) == sizeof(buf) + 2);
        assert(!memcmp(buf, expected, sizeof(buf)));
        assert(watch::caption(buf, 0, 0, -1, 0, false) == 0);
        assert(watch::caption(buf, 0, -1, 0, 0, false) == 2);
        assert(watch::caption(buf, 0, 9, 1, 0, true) == 10);
    }
    int32_t rows[watch::MaxRows * 3];
    const char16_t historySample[] = u"[{\"ts\":42,\"key\":\"x\\u0061\",\"pkg\":\"a\",\"title\":\"b\",\"sub\":\"\",\"art\":\"\",\"dur\":1,\"pos\":0,\"link\":\"\"}]";
    uint16_t str[sizeof(historySample) / sizeof(char16_t)];
    memcpy(str, historySample, sizeof(str));
    int length = int(sizeof(str) / sizeof(uint16_t)) - 1;
    for (int i = 0; i <= length; i++) {
        int count = watch::Reader{{str, i}}.scan({}, {}, {}, 43, rows);
        assert(count == (i < length ? -1 : 3));
    }
    assert(rows[2] == watch::Expired);
    {
        watch::Bytes bytes;
        assert(bytes.edit({str,length},rows,3,watch::Expired,{},{}));
        assert(bytes.size == 2 && !memcmp(bytes.data,"[]",2));
        uint16_t link[] = {'"',0xd83c,0xdf9e,'"'};
        bytes.size = 0;
        rows[2] = watch::Match;
        assert(bytes.edit({str,length},rows,3,0,{},{link,4}));
        assert(bytes.size == length+4);
        for (int j = 0; j < 2; ++j) {
            int save = rows[j];
            for (int bad : {INT32_MIN, -1, 0, length, INT32_MAX}) {
                rows[j] = bad;
                bytes.size = 0;
                assert(!bytes.edit({str,length},rows,3,0,{},{link,4}));
            }
            rows[j] = save;
        }
        for (int i=0;i<=6;i++) {
            bytes.size = watch::Bytes::Limit-i;
            assert(bytes.append({link,4}) == (i == 6));
        }
        bytes.size = 0;
        assert(!bytes.append({link+1,1}) && !bytes.append({link+2,1}));
        cache::Writer w;
        assert(watch::record(w,[&](cache::Writer& out,int) {
            out.quote({link,4});
            return out.ok();
        },-1,INT64_MAX,42));
        assert(bytes.edit({str,length},rows,3,watch::Match,{w.data,w.size},{}));
        rows[2] = watch::Expired;
    }
    int32_t spans[watch::DirectorySize]{};
    watch::Reader history{{str,length}};
    assert(history.scan({}, {}, {}, 0, rows, spans) == 3 && spans[0] == 1);
    assert(history.select({}, {}, 42, rows, spans) == 3 && !rows[2]);
    assert(history.select({}, {}, 43, rows, spans) == 3 && rows[2] == watch::Expired);
    assert(watch::selection(rows, 3) == watch::Expired);
    assert(watch::selection(rows, -1) < 0 && watch::selection(rows, 2) < 0);
    {
        int32_t full[3 * watch::MaxRows]{};
        full[3 * watch::MaxRows - 1] = watch::Expired | watch::OtherPackage;
        assert(watch::selection(full, 3 * watch::MaxRows) == (int64_t(6) << 57));
        full[2] = INT32_MAX;
        assert(watch::selection(full, 3 * watch::MaxRows) < 0);
    }
    for (int i = 0; i < 7; ++i) {
        int32_t old = spans[i];
        spans[i] = INT32_MIN;
        // The low 32 bits of a timestamp are unsigned, including 0x80000000.
        if (i == 6) {
            assert(history.select({}, {}, 2147483648LL, rows, spans) == 3 && !rows[2]);
            assert(history.select({}, {}, 2147483649LL, rows, spans) == 3 && rows[2] == watch::Expired);
        } else {
            assert(history.select({}, {}, 43, rows, spans) < 0);
        }
        spans[i] = INT32_MAX;
        (void)history.select({}, {}, 43, rows, spans);
        spans[i] = old;
    }
    auto unpack = [&](int n) {
        uint16_t copy[sizeof(str) / sizeof(uint16_t)];
        memcpy(copy, str + 1, size_t(n) * sizeof(uint16_t));
        watch::Reader reader{{copy, n}};
        watch::Row item;
        bool ok = reader.row({}, {}, {}, 0, nullptr, copy, &item) == 0 && reader.pos == n;
        if (ok) {
            for (auto field : item.strings)
                assert(field.data >= copy && field.data + field.size <= copy + n);
        }
        return ok;
    };
    for (int n = 0; n <= length - 2; ++n) assert(unpack(n) == (n == length - 2));
    for (int i = 0; i < length; ++i) {
        uint16_t old = str[i];
        for (int j = 0; j <= 127; ++j) {
            str[i] = uint16_t(j);
            (void)watch::Reader{{str, length}}.scan({}, {}, {}, 1, rows);
            (void)unpack(length - 2);
        }
        str[i] = old;
    }
    assert(scene::crop(65535, 65535, 1, 1) == 0xffffffffu);
    const uint16_t table[] = {3, 0, 't', 'v', 'o', 1, 1, 'x', 't'};
    const uint16_t term[] = {'t'};
    int8_t scores[2];
    for (int n = 0; n < 9; ++n)
        assert(text::scores({table, n}, {term, 1}, 2, 1, scores) == -1);
    assert(text::scores({table, 9}, {term, 1}, 2, 1, scores) == 0);
    assert(scores[0] == 0 && scores[1] == 4);
    const uint16_t extended[] = {0x8003, 0, 't', ' ', 0x6771, 0x33};
    const uint16_t tokyo[] = {0x6771}, kinds[] = {3};
    for (int n = 0; n < 6; ++n)
        assert(text::scores({extended, n}, {tokyo, 1}, 1, 1, scores, kinds) == -1);
    assert(text::scores({extended, 6}, {tokyo, 1}, 1, 1, scores, kinds) == 0 && scores[0] == 1);
    {
        uint16_t labels[] = {'a','b','c',0,'a','b','c','d',0,'a','b','c',0};
        uint16_t term[] = {'a','b','c','d','e'};
        assert(offers::service({labels,13},3,{term,3}) == 2);
        assert(offers::service({labels,13},3,{term,4}) == 1);
        assert(offers::service({labels,13},3,{term,5}) == 2);
        for (int n = 0; n < 13; ++n) assert(offers::service({labels,n},3,{term,3}) == -2);
        uint16_t ids[] = {2,'t','1',2,'t','2',2,'t','2',0,2,'t','4'};
        int32_t found[3];
        for (int n = 0; n < 13; ++n) assert(!offers::matches({ids,n},2,3,found));
        assert(offers::matches({ids,13},2,3,found));
        assert(found[0] == 1 && found[1] == -1 && found[2] == -1);
        ids[9] = 65535;
        assert(!offers::matches({ids,13},2,3,found));
    }
    int32_t order[offers::kMax];
    uint16_t offersTable[] = {1, 10, 'x', 1, 0, 'y', 1, 0, 'x'};
    for (int n = 0; n < 9; ++n) assert(offers::order({offersTable, n}, 3, order) == -1);
    assert(offers::order({offersTable, 9}, 3, order) == 2 && order[0] == 2 && order[1] == 1);
    for (int i = 0; i < 9; ++i) {
        uint16_t old = offersTable[i];
        for (int j = 0; j <= 65535; j += 17) {
            offersTable[i] = uint16_t(j);
            (void)offers::order({offersTable, 9}, 3, order);
            (void)text::scores({offersTable, 9}, {tokyo, 1}, 2, 1, scores, kinds);
        }
        offersTable[i] = old;
    }
    {
        int64_t times[1024];
        int32_t indices[1024], scratch[1024];
        for (int n : {0, 1, 2, 3, 7, 16, 257, 1023, 1024}) {
            for (int pattern = 0; pattern < 3; ++pattern) {
                std::vector<int32_t> expected;
                for (int i = 0; i < n; ++i) {
                    times[i] = pattern == 0 ? n - i : pattern == 1 ? (i * 71) % 43 - 5 : i;
                    if (times[i] > 0) expected.push_back(i);
                }
                std::stable_sort(expected.begin(), expected.end(), [&](int a, int b) {
                    return times[a] > times[b];
                });
                assert(sections::usage(times, n, indices, scratch) == int(expected.size()));
                assert(std::equal(expected.begin(), expected.end(), indices));
            }
        }
        assert(layout::lastWarm(276, 100, 94) == 2);
        assert(layout::lastWarm(278, 100, 94) == 3);
        for (int tag = 0; tag <= 9; ++tag) {
            float m[9];
            display::photo(m,tag,9,15,106,30);
            assert(m[6] == 0 && m[7] == 0 && m[8] == 1);
            assert(m[0]*m[0]+m[1]*m[1] == 1 && m[3]*m[3]+m[4]*m[4] == 1);
            assert(m[0]*m[3]+m[1]*m[4] == 0);
            assert((m[2] == 9 || m[2] == 106) && (m[5] == 15 || m[5] == 30));
        }
        for (int flags = 0; flags < 32; ++flags) {
            int files = menu::fileActions(flags), apps = menu::installedActions(flags);
            assert((files & 128) && (apps & 18) == 18);
            if (flags & 4) assert(!(files & 12));
            if (flags & 8) assert((files & 64) && !(files & 15));
            if (flags & 1) assert(apps == 18);
            if (flags & 2) assert(!(apps & 36));
        }
    }
    int64_t state[timeline::Length]{};
    assert(timeline::change(state, timeline::Begin, -1, 0, 0, 100) == 0);
    assert(timeline::change(state, timeline::Publish, -1, 2, 1, 100) == -1);
    assert(timeline::change(state, timeline::Publish, -1, 1, 1, 100) == 0);
    assert(timeline::change(state, timeline::Remove, 1, 0, 2, 100) == -1);
    assert(timeline::change(state, timeline::Expire, -1, 0, 101, 100) == 1);
    assert(home::navigate(home::Dock, home::Down, 7, 10, 8, -1, 0, true, true).column == 7);
    int32_t near[4];
    home::neighbours(near,7,10,8,-1);
    assert(near[0]==6 && near[1]==-1 && near[2]==-1 && near[3]==9);
    home::neighbours(near,9,10,8,7);
    assert(near[0]==8 && near[1]==-1 && near[2]==7 && near[3]==-1);
    home::neighbours(near,INT32_MAX-1,INT32_MAX,INT32_MAX,-1);
    assert(near[0]==INT32_MAX-2 && near[1]==-1 && near[2]==-1 && near[3]==-1);
    home::neighbours(near,0,0,0,0);
    for (int i : near) assert(i==-1);
    uint8_t pixels[16 * 72]{};
    artwork::Image sample{pixels,16,16,72,false};
    assert(artwork::blank(sample) && !artwork::accent(sample, false));
    pixels[3] = 9;
    assert(!artwork::blank(sample));
    pixels[0] = 27; pixels[3] = 255;
    assert(artwork::accent(sample, false) == 0xff1b0000u);
    pixels[3] = 128;
    assert(artwork::accent(sample, false) == 1);
    assert(!artwork::roundedCorner(sample));
    assert(artwork::launchEdge(sample) == 1);
    {
        std::mt19937 generator(89);
        for (int round = 0; round < 500; ++round) {
            artwork::Image src{pixels, 1 + round % 16, 1 + (round / 16) % 16, 72, round % 13 == 0};
            artwork::Bounds core(src), soft(src);
            for (int y = 0; y < src.height; ++y) {
                for (int x = 0; x < src.width; ++x) {
                    auto* p = src.pixel(x, y);
                    p[3] = generator() % (round % 3 == 0 ? 32 : round % 3 == 1 ? 200 : 256);
                    if (src.alpha(p) >= 200) core.add(x, y);
                    if (src.alpha(p) >= 32) soft.add(x, y);
                }
            }
            auto expected = core.empty() ? soft : core;
            auto actual = artwork::trim(src);
            assert(expected.left == actual.left && expected.top == actual.top &&
                   expected.right == actual.right && expected.bottom == actual.bottom);
        }
        float frame[8] = {100, 0, 0, 0};
        assert(scene::editIcon(frame, scene::Draw, 14, false, 512, 512, 360, 216) == 1);
        assert(frame[4] == 0 && frame[5] == -72 && frame[6] == 360 && frame[7] == 288);
        assert(scene::editIcon(frame, scene::Previous, 14, true, 1, 32, 256, 256) == 1 && frame[3] == 13);
        assert(scene::editIcon(frame, scene::Reset, 14, true, 1, 32, 256, 256) == 1 && frame[3] == 0);
        assert(scene::editIcon(frame, scene::Draw, 14, false, 0, 1, 1, 1) == -1);
        assert(scene::editIcon(frame, INT32_MAX, 14, false, 1, 1, 1, 1) == -1);
    }
    assert(display::sample(INT32_MAX, INT32_MAX, 1, 1) == (1 << 30));
    assert(display::coverWidth(INT32_MAX, INT32_MAX) == INT32_MAX);
    assert(display::coverChoice(-1, 0, 0) == 0);
    constexpr int64_t wideCover = (4096LL << 32) | 48;
    constexpr int64_t squareCover = (85LL << 32) | 85;
    assert(display::coverChoice(0, wideCover, squareCover) == ((2LL << 32) | 85));
    assert(layout::scaledSize(0, 1, 1920, 1080, false) == 0);
    assert(layout::scaledSize(1080, 1920, 1920, 1080, false) == ((608LL << 32) | 1080));
    assert(layout::scaledSize(INT32_MAX, 1, 1920, 1080, true) == ((int64_t(INT32_MAX) << 32) | 1080));
    float story[shelf::StoryFields];
    assert(!shelf::story(story, 0, 1, 1, 1));
    assert(!shelf::story(story, INT32_MAX, INT32_MAX, INT32_MAX, INT32_MAX));
    assert(shelf::story(story, 1920, 1080, 641, 359));
    assert(story[0] == 1280 && story[1] == 720 && story[2] == 17 && story[3] == 512);
    assert(home::advanceDelay(8, 3, true, true, true, false, false, false) == 15000);
    assert(home::advanceDelay(INT32_MAX, 2, false, true, true, false, true, true) == INT32_MAX * 1000LL);
    assert(display::player(1920,1080,0,0) == -1);
    int32_t weather[30]{INT32_MIN,INT32_MIN,INT32_MAX,0,INT32_MIN,INT32_MAX};
    display::forecast(weather,6,5,true);
    std::mt19937 random(107);
    int pictures = 0;
    for (int depth : {1, 4, 8, 24, 32}) for (int w : {1, 7, 8, 15, 31, 257, 2048}) {
        uint8_t header[40]{};
        put32(header, 40);
        put32(header + 4, w);
        put32(header + 8, 2);
        put32(header + 14, depth);
        int colors = depth <= 8 ? 1 << depth : 0;
        int size = 40 + colors * 4 + (depth * w + 31) / 32 * 4;
        icon::Dib dib{};
        assert(!dib.init(header, 22, size - 1));
        assert(dib.init(header, 22, size));
        std::vector<uint8_t> row(dib.pitch, 255), dst(w * 4), table(colors * 4, 255), mask(dib.maskPitch, 0);
        dib.render(dst.data(), row.data(), table.data(), mask.data(), true);
        for (auto b : dst) assert(b == 255);
        ++pictures;
    }
    assert(layout::sample(INT32_MAX, INT32_MAX, true) > 1);
    assert(content::stamp(1970, 1, 1, 0, 0, 0, 0, 0) == 0);
    assert(content::stamp(2000, 2, 29, 0, 0, 0, 0, 0) == 951782400000LL);
    assert(content::stamp(2100, 2, 29, 0, 0, 0, 0, 0) == content::Fallback);
    assert(content::stamp(9999, 12, 31, 23, 59, 59, 999, 0) == 253402300799999LL);
    for (int run = 0; run < 2000; ++run) {
        int n = 1 + random() % 1024;
        std::vector<uint16_t> data(n), out(n + 257);
        for (auto& value : data) value = random() % 5 ? random() % 128 : ',';
        text::View view{data.data(), n}, key{data.data(), 1};
        uint16_t city[content::CityLimit];
        (void)content::citySlug(view, run % 2, city);
        (void)places::Reader(view).read();
        (void)slides::Reader(view).read([](const slides::Slide&) { return true; });
        {
            double scroll[page_scroll::Size]{};
            (void)page_scroll::Reply(view).step(scroll, INT32_MAX, INT32_MIN);
            (void)presentation::Disposition::fields(view);
            presentation::UploadName name;
            (void)name.make(key, view);
        }
        (void)settings_archive::Reader(view).read([](settings_archive::Type, text::View,
                                                     int64_t, text::View) { return true; });
        std::vector<char> rawCss(data.begin(),data.end());
        (void)css::unwrap(rawCss.data(),n);
        checkPreferences(view,key,run);
        checkCloud(view);
        checkFeed(view);
        checkWeather(view,run%3,run%2);
        cache::Writer writer;
        writer.quote(view);
        assert(writer.ok());
        cache::Queries queries(view);
        (void)cache::Queries::lengths(view);
        if (queries.read()) (void)queries.prepend(view,writer);
        remote::KeyOrder keys;
        int32_t buttons[remote::KeyOrder::Limit];
        (void)remote::targetCode(view);
        memcpy(out.data(), data.data(), n*sizeof(uint16_t));
        (void)profiles::filter(out.data(), n, key);
        (void) keys.add(view, run % 2);
        (void) keys.resolve(view, buttons);
        (void) storage::pickerFile(reinterpret_cast<const char*>(data.data()), n, run % 4 + 1);
        (void) content::timestamp(view, run % 3);
        (void) content::episode(key, view);
        int32_t boxes[layout::PanelSize], picker[4 + 128];
        float unit = .5f + (run % 128) * .75f;
        layout::Controls controls(unit);
        controls.panel(run % 128, true, boxes);
        assert(boxes[0] > 0 && boxes[1] > 0);
        (void) overlay::separated(boxes, unit);
        float projected[overlay::DockFloats];
        int32_t row[overlay::RowHeader + overlay::RowLimit];
        overlay::row(row, run % overlay::RowLimit + 1, 1750, 188, 30, 30, unit);
        assert(row[0] == 113 && row[1] == 173);
        overlay::dock(projected, 32768, 32768, 32768, 32768, 360, 216, 0, 0, 360, 216);
        assert(projected[4] < 0 && projected[7] > 32768 && projected[11] == 32768);
        int32_t tabs[overlay::Header + 2 * overlay::MaxProfiles], switcher[overlay::DeckSize];
        overlay::tabs(tabs, unit, run % 2, run % 3 == 1, run % 129);
        overlay::deck(switcher, 1920, 1080, unit);
        float motion[15 + 2 * overlay::MaxProfiles] = {};
        for (float& value : motion) value = float(random() % 100000) / 10;
        overlay::profileFrame(motion, run % 129, run % 3 ? (run % 101) / 100.f : -1.f);
        int32_t windows[4 + display::AudioRows] = {};
        for (int32_t& value : windows) value = random() % 2;
        display::audioRows(windows, run % 129, 1000000, 1000000);
        {
            int32_t flags[policy::audio::Limit], order[policy::audio::Limit];
            int devices = run % (policy::audio::Limit + 1);
            for (int i = 0; i < devices; ++i) flags[i] = int32_t(data[i % n] & 255) | ((i % 15) << 8);
            assert(policy::audio::order(flags, devices, order) >= 0);
            int last[] = {-1, -1, -1};
            int group = 0;
            for (int i = 0; i < devices; ++i) {
                int j = order[i] >> 8;
                assert(j >= 0 && j < devices && (order[i] & 255) <= policy::audio::ForgetUnavailable);
                assert(policy::audio::group(flags[j]) >= group);
                group = policy::audio::group(flags[j]);
                assert(j > last[group]);
                last[group] = j;
            }
        }
        assert(windows[3] >= windows[2] && windows[1] >= 0);
        (void) display::audioCapacity(1000000, n, 1000000, INT32_MAX);
        bool changed;
        memcpy(out.data(), data.data(), n * sizeof(uint16_t));
        int size = display::line(out.data(), n, run % 3, changed);
        assert(size >= -1 && size <= n);
        assert(switcher[0] == 1440 && switcher[1] == 810 && switcher[18] == 2);
        (void) overlay::logo(1440, 810, n, 20 + run, run % 2);
        (void) overlay::progress(INT64_MAX - n, INT64_MAX, run, 1.75f, 1440);
        int rows = run % 128 + 1;
        controls.picker(unit, 1080, rows, run % 2 + 1, picker);
        assert(picker[2] == picker[3 + rows] + picker[1]);
        float deck[64 * 4];
        assert(layout::deck(deck, 64, run % 64, 1920, 1440, run % 2, unit, 0, 1920, 100) >= 0);
        int64_t times[content::Batch];
        int ids[content::Batch];
        for (int i = 0; i < content::Batch; ++i) {
            times[i] = view.data[i % n];
            ids[i] = i;
        }
        content::newest(times, ids, content::Batch, rows);
        for (int i = 1; i < rows; ++i) {
            assert(times[i - 1] >= times[i]);
            if (times[i - 1] == times[i]) assert(ids[i - 1] < ids[i]);
            assert(times[i] == view.data[ids[i] % n]);
        }
        profiles::Row model;
        (void) model.parse(view);
        assert(profiles::prepare(view, true, false, out.data()) <= n);
        assert(profiles::prepare(view, false, run % 2, out.data()) <= n);
        (void) families::classify(view);
        int64_t programs[256 * 3]{};
        (void) policy::programSlot(programs, run % 257, 256, run % 2 ? 0 : 3,
                run, int64_t(n), INT64_MAX, INT64_MIN);
        (void) families::aliases(view, run % 2);
        int8_t codes[families::Batch];
        for (auto& code : codes) code = int8_t((random() % 18) | ((random() % 4) << 5));
        int32_t result[families::Fields];
        assert(families::row(codes, run % 257, n, view, key, key, key, result));
        int32_t scores[families::MaxRows], winners[families::MaxRows];
        for (int i = 0; i < n; ++i) scores[i] = int32_t(random() % 420) - 100;
        int hits = families::best(scores, n, run % 2, winners);
        assert(hits >= 0 && hits <= n);
        for (int i = 1; i < hits; ++i) {
            int a = winners[i - 1], b = winners[i];
            assert(scores[a] > scores[b] || (scores[a] == scores[b] && a < b));
        }
        sections::PackageList packages;
        if (packages.parse(view, run % 3))
            for (int i = 0; i < packages.count; ++i)
                assert(packages.spans[i].start + packages.spans[i].length <= n);
        sections::Saved candidates;
        (void) candidates.append(view,key);
        (void) sections::image(view);
        uint16_t clean[260];
        assert(sections::paragraph(view,clean) <= 260);
        (void) sections::input(1000, false, view, key);
        (void) storage::kind(data.data(), n, true);
        (void) storage::number(data.data(), n, run % 2);
        catalog::Packages unique;
        assert(unique.add(view) == 1 && unique.add(view) == 0);
        catalog::Order order(view);
        if (order.parse(true)) {
            int output[catalog::Max];
            order.bind(0, key);
            assert(order.finish(output, catalog::Max, nullptr, 0) == catalog::Max);
            assert(order.scenes(output, catalog::Max, order) <= 1);
        }
        (void) text::recent(view, key, run % 2, 12, out.data());
        (void) text::match(view, view, key);
        (void) text::link(view);
        (void) text::mode(view);
        (void) text::filename(view);
        (void) policy::met(view);
        std::vector<uint8_t> bytes(n);
        for (auto& v : bytes) v = random();
        if (n >= 6) {
            put32(bytes.data(), 1 << 16);
            bytes[5] = 0;
        }
        (void) icon::entry(bytes.data(), n);
        (void) walls::valid(reinterpret_cast<const char*>(bytes.data()), n);
        std::vector<uint16_t> filename(n);
        int units = filenames::decode(reinterpret_cast<const char*>(bytes.data()), n,filename.data());
        assert(units >= -1 && units <= n);
        (void) shelf::Reader(view).read([](const shelf::Item&) { return true; });
        (void) shelf::Trends().read(view);
        (void) forecast::Reader(view).read(0, key);
        int32_t sizes[shelf::MaxSources], picks[shelf::MaxSources * shelf::MaxRounds];
        for (int i = 0; i < shelf::MaxSources; ++i) sizes[i] = (i + run) % 21;
        int total = shelf::candidates(sizes, shelf::MaxSources, 3, run, picks);
        assert(total >= 0 && total <= shelf::MaxSources * 3);
        for (int i = 0; i < total; ++i) {
            int source = picks[i] >> 16;
            assert(source >= 0 && source < shelf::MaxSources && (picks[i] & 65535) < sizes[source]);
        }
        float wall[4];
        scene::wallpaper(wall, 1 + n, 1 + run, 1920, 1080, run % 2);
        int64_t history[remote::VolumeFields] = {}, watched[remote::PollFields] = {};
        for (int t = 0; t < 12; ++t) {
            int dir = int(random() % 3) - 1;
            int64_t now = t == 11 ? INT64_MAX : 70 * t;
            assert(remote::volume(history, 1 + t % 4, dir, t % 3, t % 2, now) >= 0);
            assert(remote::poll(watched, run % 2, dir, int(random() % 3) - 1, run % 3, now, t % 2) >= 0);
        }
        int64_t playback[2];
        assert(watch::session(playback, 1, 3, INT64_MAX, 100, 3, 1, 1.f) == -1);
        assert(watch::session(playback, 0, 0, INT64_MIN, -1, 3, INT64_MIN, 1.f) == -1);
        assert(watch::session(playback, 0, 0, 9700, 10000, 3, 0, 1.f) == 0);
        int32_t lines[5]{};
        int32_t header[receive::Slots]{};
        (void) receive::end(bytes.data(),n,header[0],header[1]);
        (void) receive::fields(bytes.data(),n,header);
        auto body = bytes;
        receive::Chunks chunks{};
        int decoded = chunks.decode(body.data(),n);
        assert(decoded >= -1 && decoded <= n);
        uint8_t prefix[remote::KeyLine]{};
        int64_t events = remote::keyEvents(bytes.data(),n,prefix,run%(remote::KeyLine+1));
        assert(events == -1 || (events >= 0 && (events & 1023) <= remote::KeyLine));
        for (int flags = 0; flags < 4; ++flags) {
            lines[0] = flags & 2 ? -1 : 0;
            int read = remote::scan(bytes.data(), n, flags & 1, flags & 2, lines);
            assert(read >= -1 && read <= n);
            for (int at : {1, 3})
                assert(lines[at] >= -1 && lines[at] <= lines[at+1] && lines[at+1] <= n);
        }
        (void) text::video(bytes.data(), n);
        if (n < 16) continue;
        put32(bytes.data(), 0x31575654);
        put32(bytes.data() + 4, 1);
        words::Table table;
        assert(table.open(bytes.data(), n));
        (void) table.valid();
        (void) table.find(int32_t(table.number(8)), key.data, 1);
        const uint8_t* chars;
        uint32_t length;
        (void) table.value(0, chars, length);
        assert(!table.value(1, chars, length));
    }
    std::printf("Core ASan/UBSan: %d DIB rows and 2000 bounded inputs passed\n", pictures);
}
