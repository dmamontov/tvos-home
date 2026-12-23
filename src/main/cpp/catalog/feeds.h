#pragma once
#include "common/json_stream.h"
#include "catalog/shelf.h"

namespace feeds {
using text::View;
constexpr int MaxChars = 1024 * 1024, MaxGenres = 128;
constexpr int GenreChars = 65536, GenreName = 512;

// Preserve LinkedHashMap semantics. A repeated id updates the label in
// its first slot. Escaped strings stay in this reader until JNI copies them.
class Genres : private fields::Stream<2048> {
    View names[MaxGenres]{};
public:
    int32_t ids[MaxGenres];
    int count = 0;
    explicit Genres(View json) : Stream(json) {}

    bool read() {
        if (!input.data || input.size < 2 || input.size > GenreChars) return false;
        space();
        if (!member("genres", [&] {
            return array([&](int index) {
                if (index >= MaxGenres) return false;
                constexpr const char* keys[] = {"id", "name"};
                int32_t id = 0;
                View name{};
                bool found = false;
                if (!object(keys, [&](int key) {
                    if (key == 1) return string(name);
                    found = true;
                    return int32(id);
                }) || !found || !name.data || name.size > GenreName) return false;
                int slot = 0;
                while (slot < count && ids[slot] != id) ++slot;
                if (slot == count) ids[count++] = id;
                names[slot] = name;
                return true;
            });
        })) return false;
        space();
        return at == input.size;
    }

    View label(int slot, uint16_t (&scratch)[GenreName]) const {
        View name = names[slot];
        int start = 0, dest = 0;
        for (int i = 0; i < name.size; ++i) {
            int length;
            if (name.at(i, "Action & Adventure")) length = int(sizeof("Action & Adventure") - 1);
            else if (name.at(i, "Sci-Fi & Fantasy")) length = int(sizeof("Sci-Fi & Fantasy") - 1);
            else continue;
            // Both shortened labels keep their first six UTF-16 units.
            int n = i + 6 - start;
            memcpy(scratch + dest, name.data + start, size_t(n) * sizeof(uint16_t));
            dest += n;
            start = i + length;
            i = start - 1;
        }
        if (!start) return name;
        int n = name.size - start;
        memcpy(scratch + dest, name.data + start, size_t(n) * sizeof(uint16_t));
        return {scratch, dest + n};
    }
};

enum Source { JustWatch, Cinemeta, Tmdb };
enum Field { Title, Overview, Backdrop, Logo, Year, Link, Genre1, Genre2, FieldCount };

struct SourceInfo {
    int source;
    bool tv;
    View service;
    const int32_t* ids;
    int genres;
};

struct Card {
    View fields[FieldCount]{};
    int32_t id = 0;
    int genres[2] = {-1, -1};
    double rating = 0;
    bool eligible = false;
};

// Title search reuses the card fields. Logo and Link carry the poster and
// IMDb ID. Service links stay with their offers, in the provider's order.
enum OfferField { Service, Technical, Monetization, Web, DeepLink, Icon, OfferFields };
struct Offer { View fields[OfferFields]{}; };

// Search.tidyService removes each phrase once per occurrence in order,
// then uses String.trim (code units through U+0020).
inline bool tidy(View& name, uint16_t (&buffer)[256]) {
    if (!name.size) return true;
    if (name.size > 256) return false;
    auto remove = [&](const auto& phrase) {
        int length = 0;
        for (int i=0; i<name.size;) {
            if (name.at(i,phrase)) i += int(sizeof(phrase)-1);
            else buffer[length++] = name.data[i++];
        }
        name = {buffer,length};
    };
    remove(" Free with Ads");
    remove(" with Ads");
    remove(" Amazon Channel");
    while (name.size > 0 && *name.data <= 32) { ++name.data; --name.size; }
    while (name.size > 0 && name.data[name.size-1] <= 32) --name.size;
    return true;
}

inline int32_t hash(View id) {
    uint32_t h = 0;
    for (int i = 0; i < id.size; ++i) h = 31*h + id.data[i];
    return int32_t(h);
}

class Reader : private fields::Stream<8192> {
    SourceInfo info;
    int offsets[shelf::MaxPool];
    int count = 0;

    // Return indices into the caller's genre table. Keep duplicates and
    // ignore unknown genres without consuming one of the two display slots.
    void genre(Card& row, int32_t id) {
        for (int i = 0; i < info.genres; ++i) if (info.ids[i] == id) {
            row.genres[row.genres[0] < 0 ? 0 : 1] = i;
            break;
        }
    }

    bool genres(Card& row, bool search = false) {
        if (literal("null")) return true;
        return array([&](int n) {
            if (info.source == Cinemeta) return n >= 2 ? skip() : string(row.fields[Genre1+n]);
            if (search) {
                if (n >= 2) return skip();
                constexpr const char* names[] = {"translation"};
                View& name = row.fields[Genre1+n];
                name = {input.data,0};
                return object(names,[&](int) { return string(name); });
            }
            if (row.genres[1] >= 0) return skip();
            if (info.source == Tmdb) {
                int32_t id;
                if (!int32(id)) return false;
                genre(row,id);
                return true;
            }
            constexpr const char* keys[] = {"shortName"};
            return object(keys, [&](int) {
                View code;
                if (!string(code)) return false;
                if (code.size == 3 && code.data[0] < 128 && code.data[1] < 128 && code.data[2] < 128)
                    genre(row, (code.data[0] << 16) | (code.data[1] << 8) | code.data[2]);
                return true;
            });
        });
    }

    bool offers(Card& row) {
        if (literal("null")) return true;
        return array([&](int) {
            if (row.fields[Link].data) return skip();
            View service{}, url{input.data,0};
            constexpr const char* keys[] = {"package","standardWebURL"};
            if (!object(keys, [&](int k) {
                if (k == 1) return string(url);
                return member("technicalName", [&] { return string(service); });
            }) || !service.data) return false;
            if (service.size == info.service.size && service.at(0,info.service)) row.fields[Link] = url;
            return true;
        });
    }

    // Only fields that Search.clean handles this way can collapse JSON
    // null, the literal string "null" and an absent value.
    bool clean(View& value) {
        if (literal("null")) return true;
        if (!string(value)) return false;
        if (value.size == 4 && value.at(0,"null")) value = {};
        return true;
    }

    bool content(Card& row, bool search = false) {
        constexpr const char* keys[] = {"title","shortDescription","backdrops","originalReleaseYear",
                                        "scoring","genres","posterUrl","externalIds"};
        return object(keys, [&](int k) {
            switch (k) {
                case 0: return string(row.fields[Title]);
                case 1: return search ? clean(row.fields[Overview]) : string(row.fields[Overview]);
                case 2:
                    return literal("null") || array([&](int n) {
                        if (n) return skip();
                        if (search) {
                            constexpr const char* key[] = {"backdropUrl"};
                            row.fields[Backdrop] = {input.data,0};
                            return object(key,[&](int) { return string(row.fields[Backdrop]); });
                        }
                        return member("backdropUrl", [&] { return string(row.fields[Backdrop]); });
                    });
                case 3: {
                    if (literal("null")) return true;
                    int start = at;
                    int32_t y;
                    if (!int32(y)) return false;
                    if (y > 0) row.fields[Year] = {input.data+start,at-start};
                    return true;
                }
                case 4: {
                    constexpr const char* score[] = {"imdbScore"};
                    return literal("null") || object(score,[&](int) { return rating(row.rating,true); });
                }
                case 5: return genres(row,search);
                case 6: return search ? clean(row.fields[Logo]) : skip();
                default: {
                    if (!search) return skip();
                    constexpr const char* ids[] = {"imdbId"};
                    return literal("null") || object(ids,[&](int) { return clean(row.fields[Link]); });
                }
            }
        });
    }

    bool justWatch(Card& row) {
        return member("node", [&] {
            constexpr const char* keys[] = {"id","content","offers"};
            bool hasContent = false;
            if (!object(keys,[&](int k) {
                if (k == 1) {
                    hasContent = true;
                    return content(row);
                }
                if (k == 2) return offers(row);
                View id;
                if (!string(id)) return false;
                int32_t h = hash(id);
                row.id = h < 0 && h != INT32_MIN ? -h : h;
                return true;
            }) || !hasContent) return false;
            row.eligible = row.fields[Backdrop].data != nullptr;
            return true;
        });
    }

    bool year(View& out) {
        if (at < input.size && input.data[at] == '"') return string(out);
        int start = at;
        int32_t value;
        if (!int32(value) || value < 0 || input.data[start] == '-') return false;
        out = {input.data+start, at-start};
        return true;
    }

    bool cinemeta(Card& row, bool search = false) {
        const char* keys[] = {"id","name","description","background",search ? "poster" : "logo",
                              "releaseInfo","year","imdbRating","genres"};
        View fallback{};
        if (!object(keys,[&](int k) {
            switch (k) {
                case 0: return string(row.fields[Link]);
                case 1: return string(row.fields[Title]);
                case 2: return string(row.fields[Overview]);
                case 3: return string(row.fields[Backdrop]);
                case 4: return string(row.fields[Logo]);
                case 5: return year(row.fields[Year]);
                case 6: return year(fallback);
                case 7: return rating(row.rating,true);
                default: return genres(row);
            }
        })) return false;
        if (!row.fields[Year].data) row.fields[Year] = fallback;
        View id = row.fields[Link];
        row.eligible = id.at(0,"tt") && (search || row.fields[Backdrop].size);
        if (!search) row.id = hash(id);
        return true;
    }

    bool searchNode(Card& row, bool& tv, int& offersAt) {
        return member("node",[&] {
            constexpr const char* keys[] = {"objectType","content","offers"};
            return object(keys,[&](int k) {
                if (!k) {
                    if (literal("null")) return true;
                    View kind;
                    if (!string(kind)) return false;
                    tv = kind.size == 4 && kind.at(0,"SHOW");
                    return true;
                }
                if (k == 1) {
                    if (literal("null")) return true;
                    row.eligible = true;
                    return content(row,true);
                }
                if (literal("null")) return true;
                // Offers can precede content. Hold only the offset until
                // we know whether this title will be shown.
                offersAt = at;
                return skip();
            });
        });
    }

    bool searchOffer(Offer& offer, bool& present) {
        constexpr const char* keys[] = {"package","monetizationType","standardWebURL","deeplinkURL"};
        return object(keys,[&](int k) {
            if (k == 1) return string(offer.fields[Monetization]);
            if (k > 1) return clean(offer.fields[k == 2 ? Web : DeepLink]);
            if (literal("null")) return true;
            present = true;
            constexpr const char* names[] = {"clearName","technicalName","icon"};
            return object(names,[&](int n) {
                return n == 2 ? clean(offer.fields[Icon]) : string(offer.fields[n]);
            });
        });
    }

    bool tmdb(Card& row) {
        const char* keys[] = {"id",info.tv ? "name" : "title","overview","backdrop_path",
                              info.tv ? "first_air_date" : "release_date","vote_average","genre_ids"};
        bool hasId = false;
        if (!object(keys,[&](int k) {
            switch (k) {
                case 0: hasId = true; return int32(row.id);
                case 1: return string(row.fields[Title]);
                case 2: return string(row.fields[Overview]);
                case 3: return literal("null") || string(row.fields[Backdrop]);
                case 4: return string(row.fields[Year]);
                case 5: return rating(row.rating,true);
                default: return genres(row);
            }
        })) return false;
        View image = row.fields[Backdrop];
        row.eligible = image.size && !(image.size == 4 && image.at(0,"null"));
        return !row.eligible || hasId;
    }

    bool card(Card& row) {
        used = 0;
        if (info.source == JustWatch) return justWatch(row);
        if (!(info.source == Cinemeta ? cinemeta(row) : tmdb(row))) return false;
        View& y = row.fields[Year];
        y.size = y.size < 4 ? 0 : 4;
        return true;
    }

    bool collect() {
        return array([&](int) {
            if (count >= shelf::MaxPool) return skip();
            int pos = at;
            Card row;
            if (!card(row)) return false;
            if (row.eligible) offsets[count++] = pos;
            return true;
        });
    }

public:
    explicit Reader(View json) : Stream(json), info{} {}

    // Both callbacks copy fields immediately into a private result. The
    // caller resolves apps and publishes rows only after full validation.
    template<class TitleSink, class OfferSink>
    bool titles(bool catalog, bool series, TitleSink title, OfferSink offer) {
        if (!input.data || input.size < 2 || input.size > MaxChars) return false;
        info.source = catalog ? Cinemeta : JustWatch;
        auto rows = [&] {
            return array([&](int i) {
                if (catalog && i >= 10) return skip();
                if (i >= 20) return false;
                used = 0;
                Card row;
                int pos = -1;
                bool tv = false;
                if (catalog) {
                    if (!cinemeta(row,true)) return false;
                    tv = series;
                    auto& year = row.fields[Year];
                    year.size = year.size < 4 ? 0 : 4;
                } else if (!searchNode(row,tv,pos)) return false;
                if (!row.eligible) return true;
                if (!title(row,tv)) return false;
                if (pos < 0) return true;
                int end = at;
                at = pos;
                if (!array([&](int n) {
                    if (n >= 128) return false;
                    used = 0;
                    Offer entry;
                    bool present = false;
                    uint16_t name[256];
                    return searchOffer(entry,present) &&
                           (!present || (tidy(entry.fields[Service],name) && offer(entry)));
                })) return false;
                at = end;
                return true;
            });
        };
        space();
        bool ok = catalog ? member("metas",rows) : member("data",[&] {
            return member("popularTitles",[&] { return member("edges",rows); });
        });
        space();
        return ok && at == input.size;
    }

    // Keep only offsets until the entire response is validated. A pool's
    // own permutation depends on earlier pool sizes, never on later pools.
    // Replay just the three candidates that can reach tvOS Home.
    template<class Emit>
    int read(SourceInfo provider, const int32_t* previous, int pools, uint64_t seed, Emit emit) {
        if (!input.data || input.size < 2 || input.size > MaxChars || pools < 0 || pools >= shelf::MaxSources
                || (pools && !previous) || provider.source < JustWatch || provider.source > Tmdb
                || provider.genres < 0 || provider.genres > MaxGenres || (provider.genres && !provider.ids)
                || (provider.source == JustWatch && (!provider.service.data || !provider.service.size))) return -1;
        info = provider;
        space();
        bool valid;
        if (info.source == JustWatch) {
            valid = member("data",[&] {
                return member("popularTitles",[&] { return member("edges",[&] { return collect(); }); });
            });
        } else valid = member(info.source == Tmdb ? "results" : "metas",[&] { return collect(); });
        space();
        if (!valid || at != input.size) return -1;
        int32_t sizes[shelf::MaxSources], order[shelf::MaxSources*shelf::MaxRounds];
        for (int i = 0; i < pools; ++i) sizes[i] = previous[i];
        sizes[pools] = count;
        int n = shelf::candidates(sizes,pools+1,shelf::MaxRounds,seed,order);
        if (n < 0) return -1;
        for (int i = 0; i < n; ++i) {
            if ((order[i] >> 16) != pools) continue;
            int index = order[i] & 65535;
            at = offsets[index];
            Card row;
            if (!card(row) || !row.eligible || !emit(index,row)) return -1;
        }
        return count;
    }

    // The result may borrow this reader's scratch storage for escaped URLs.
    bool logo(View& best) & {
        if (!input.data || input.size < 2 || input.size > MaxChars) return false;
        space();
        best = {input.data,0};
        bool english = false;
        if (!member("logos",[&] {
            return array([&](int) {
                if (english) return skip();
                View language{}, file{input.data,0};
                constexpr const char* keys[] = {"iso_639_1","file_path"};
                if (!object(keys,[&](int k) {
                    return k ? string(file) : literal("null") || string(language);
                })) return false;
                english = language.size == 2 && language.at(0,"en");
                if (english || !best.size) best = file;
                return true;
            });
        })) return false;
        space();
        return at == input.size;
    }
};
} // namespace feeds
