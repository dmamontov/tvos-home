#pragma once
#include "common/json_stream.h"
#include "weather/forecast.h"
#include "catalog/content.h"
#include "optimizer/policy.h"

// Network payloads are larger than the app's weather cache. Preserve all
// hours and days for subsequent reads of that cache. Android converts wall
// times with its own Calendar, including skipped and repeated hours.
namespace weather {
using text::View;
enum Source { OpenMeteo, Met, Wttr };
enum Header { Temp, Feels, Code, Daylight, Humidity, Wind, Hours, Days, Samples, HeaderSize };
constexpr int MaxChars = 512*1024, MaxHours = 48, MaxDays = 10;
constexpr int Values = HeaderSize + 4*(MaxHours + MaxDays);
constexpr int64_t HourMs = 3600000;

inline int rounded(double value) {
    double base = floor(value);
    return int(base) + (value - base >= .5);
}

inline int64_t date(View value, bool time) {
    if (value.size != (time ? 16 : 10) || value.data[4] != '-' || value.data[7] != '-' ||
            (time && (value.data[10] != 'T' || value.data[13] != ':'))) return -1;
    int y = content::number(value,0,4), m = content::number(value,5,2), d = content::number(value,8,2);
    int hh = time ? content::number(value,11,2) : 0, mm = time ? content::number(value,14,2) : 0;
    if (content::stamp(y,m,d,hh,mm,0,0,0) == content::Fallback) return -1;
    return (y*10000 + m*100 + d)*10000LL + hh*100 + mm;
}

class Reader : private fields::Stream<1024> {
    bool fahrenheit;
    int64_t now;
    int64_t* hour(int i) { return values + HeaderSize + 4*i; }
    int64_t* day(int i) { return values + HeaderSize + 4*MaxHours + 4*i; }

    bool reading(int64_t& result) {
        double value;
        if (!decimal(value) || fabs(value) > 100000) return false;
        result = rounded(value);
        return true;
    }

    bool whole(int64_t& out, bool quoted = false) {
        bool quote = quoted && take('"');
        return integer(out) && out >= INT32_MIN && out <= INT32_MAX && (!quote || take('"'));
    }

    bool current() {
        constexpr const char* keys[] = {"temperature_2m","apparent_temperature","weather_code",
                "is_day","relative_humidity_2m","wind_speed_10m"};
        unsigned seen = 0;
        return object(keys,[&](int k) {
            seen |= 1u << k;
            if (k == Temp || k == Feels || k == Wind) return reading(values[k]);
            return whole(values[k]);
        }) && (seen & 7) == 7;
    }

    bool series(bool daily) {
        const char* keys[] = {"time",daily ? "weather_code" : "temperature_2m",
                daily ? "temperature_2m_max" : "weather_code",daily ? "temperature_2m_min" : "is_day",
                "precipitation_probability_max"};
        int lengths[5] = {-1,-1,-1,-1,-1};
        if (!object(keys,[&](int k) {
            if (k == 4 && (!daily || literal("null"))) return daily || skip();
            lengths[k] = 0;
            return array([&](int i) {
                if (i >= (daily ? MaxDays : MaxHours)) return false;
                ++lengths[k];
                int64_t* row = daily ? day(i) : hour(i);
                if (k == 0) {
                    View text;
                    if (!string(text)) return false;
                    if (!daily) return (row[0] = date(text,true)) >= 0;
                    if (date(text,false) < 0) return false;
                    labels[i+1] = text;
                    return true;
                }
                if (k == 4) return literal("null") || whole(row[3]);
                if (daily) return k == 1 ? whole(row[0]) : reading(row[k-1]);
                return k == 1 ? reading(row[1]) : whole(row[k]);
            });
        })) return false;
        if (lengths[0] < 0) return false;
        for (int k = 1; k < 4; ++k) if (lengths[k] != lengths[0]) return false;
        values[daily ? Days : Hours] = lengths[0];
        return true;
    }

    bool open() {
        constexpr const char* keys[] = {"current","hourly","daily","timezone"};
        unsigned seen = 0;
        return object(keys,[&](int k) {
            seen |= 1u << k;
            if (k == 0) return current();
            if (k == 3) return string(labels[0]);
            return series(k == 2);
        }) && (seen & 7) == 7;
    }

    // wttr.in sends temperatures, codes and hour-of-day values as strings.
    bool condition() {
        const char* keys[] = {fahrenheit ? "temp_F" : "temp_C", fahrenheit ? "FeelsLikeF" : "FeelsLikeC",
                "humidity",fahrenheit ? "windspeedMiles" : "windspeedKmph","weatherCode"};
        constexpr int dest[] = {Temp,Feels,Humidity,Wind,Code};
        values[Code] = 116;
        unsigned seen = 0;
        if (!array([&](int n) {
            if (n) return skip();
            return object(keys,[&](int k) {
                seen |= 1u << k;
                return whole(values[dest[k]],true);
            });
        }) || !(seen & 1)) return false;
        if (!(seen & 2)) values[Feels] = values[Temp];
        values[Code] = policy::wwo(int(values[Code]));
        return true;
    }

    bool interval(int64_t* summary) {
        if (values[Hours] >= MaxHours) return false;
        int64_t* row = hour(int(values[Hours]++));
        const char* keys[] = {"time",fahrenheit ? "tempF" : "tempC","weatherCode","chanceofrain"};
        row[2] = 116;
        unsigned seen = 0;
        if (!object(keys,[&](int k) {
            seen |= 1u << k;
            return whole(row[k],true);
        }) || (seen & 3) != 3 || row[0] < 0 || row[0] > 2359 || row[0] % 100 >= 60) return false;
        row[2] = policy::wwo(int(row[2]));
        if (row[0] == 1200) summary[0] = row[2];
        if (row[3] > summary[3]) summary[3] = row[3];
        row[3] = row[0] >= 600 && row[0] < 1800;
        return true;
    }

    bool localDay(int i) {
        if (i >= MaxDays) return false;
        const char* keys[] = {"date",fahrenheit ? "maxtempF" : "maxtempC",
                             fahrenheit ? "mintempF" : "mintempC","hourly"};
        int64_t* row = day(i);
        row[0] = 3;
        row[3] = 0;
        int first = int(values[Hours]), seen = 0;
        if (!object(keys,[&](int k) {
            seen |= 1 << k;
            if (!k) return string(labels[i+1]);
            if (k == 3) return array([&](int) { return interval(row); });
            return whole(row[k],true);
        }) || seen != 15) return false;
        int64_t stamp = date(labels[i+1],false);
        if (stamp < 0) return false;
        for (int j = first; j < values[Hours]; ++j) hour(j)[0] += stamp;
        ++values[Days];
        return true;
    }

    bool wttr() {
        constexpr const char* keys[] = {"current_condition","weather","nearest_area"};
        unsigned seen = 0;
        return object(keys,[&](int k) {
            seen |= 1u << k;
            if (!k) return condition();
            if (k == 1) return array([&](int i) { return localDay(i); });
            return array([&](int i) {
                if (i) return skip();
                return member("areaName",[&] {
                    return array([&](int n) {
                        if (n) return skip();
                        return member("value",[&] { return string(labels[0]); });
                    });
                });
            });
        }) && (seen & 3) == 3;
    }

    struct MetRow {
        double temp = 0, wind = 0, humidity = 50;
        View one{}, six{};
        bool hasOne = false;
        int64_t t = content::Fallback;
    };

    bool details(MetRow& row) {
        constexpr const char* keys[] = {"air_temperature","wind_speed","relative_humidity"};
        bool have = false;
        return object(keys,[&](int k) {
            if (k == 0) have = true;
            return decimal(k == 0 ? row.temp : k == 1 ? row.wind : row.humidity);
        }) && have && fabs(row.temp) <= 150 && fabs(row.wind) <= 1000 && fabs(row.humidity) <= 1000;
    }

    bool period(View& sym) {
        constexpr const char* summary[] = {"summary"}, *code[] = {"symbol_code"};
        return literal("null") || object(summary,[&](int) {
            return literal("null") || object(code,[&](int) { return string(sym); });
        });
    }

    bool observations(MetRow& row) {
        constexpr const char* keys[] = {"instant","next_1_hours","next_6_hours"};
        bool have = false;
        return object(keys,[&](int k) {
            if (k == 0) {
                have = true;
                return member("details",[&] { return details(row); });
            }
            if (k == 1) row.hasOne = true;
            return period(k == 1 ? row.one : row.six);
        }) && have;
    }

    int convert(double c) const { return rounded(fahrenheit ? c*9/5+32 : c); }

    bool metSample(int i, bool& first) {
        if (i >= forecast::MaxSamples) return false;
        used = 0;
        MetRow row;
        constexpr const char* keys[] = {"time","data"};
        bool have = false;
        if (!object(keys,[&](int k) {
            if (k == 1) {
                have = true;
                return observations(row);
            }
            View time;
            if (!string(time)) return false;
            row.t = content::timestamp(time, content::Weather);
            return row.t != content::Fallback;
        }) || !have || row.t == content::Fallback) return false;

        View sym = row.one.data ? row.one : row.six;
        int code = sym.data ? policy::met(sym) : 3;
        int noon = row.six.data ? policy::met(row.six) : code;
        if (code < 0 || noon < 0) return false;
        bool daylight = true;
        for (int j = 0; j < sym.size; ++j) if (sym.at(j,"night")) { daylight = false; break; }
        int temp = convert(row.temp);
        if (first && row.t <= now + HourMs) {
            values[Temp] = temp;
            values[Feels] = convert(policy::apparent(row.temp,row.humidity,row.wind));
            values[Humidity] = rounded(row.humidity);
            values[Wind] = rounded(fahrenheit ? row.wind*2.237 : row.wind*3.6);
            values[Code] = code;
            values[Daylight] = daylight;
            first = false;
        }
        if (row.t >= now - HourMs && row.t <= now + 24*HourMs && row.hasOne) {
            if (values[Hours] >= MaxHours) return false;
            int64_t* dest = hour(int(values[Hours]++));
            dest[0] = row.t;
            dest[1] = temp;
            dest[2] = code;
            dest[3] = daylight;
        }
        samples[3*i] = row.t;
        samples[3*i+1] = 0; // Android supplies the zone offset for each instant.
        samples[3*i+2] = int64_t(temp)*4294967296LL + uint32_t(sym.data ? noon : -1);
        ++values[Samples];
        return true;
    }

    bool met() {
        bool first = true;
        return member("properties",[&] {
            return member("timeseries",[&] {
                return array([&](int i) { return metSample(i,first); });
            });
        }) && !first;
    }

public:
    int64_t values[Values]{}, samples[3*forecast::MaxSamples];
    View labels[1+MaxDays]{};

    Reader(View input, bool f, int64_t instant) : Stream(input), fahrenheit(f), now(instant) {}

    bool read(int source) {
        if (!input.data || input.size < 2 || input.size > MaxChars ||
                now < 0 || now > 253402214399999LL) return false;
        values[Daylight] = 1;
        for (int i = 0; i < MaxDays; ++i) day(i)[3] = -1;
        space();
        bool ok = source == OpenMeteo ? open() : source == Wttr ? wttr() : source == Met && met();
        space();
        return ok && at == input.size;
    }
};
} // namespace weather
