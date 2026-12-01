#pragma once

/* libc and filesystem helpers for jktt. Calendar arithmetic lives here rather
 * than in jank: jank multiplies two integers that both fit in 32 bits with
 * 32-bit arithmetic, so (* 1000 seconds) overflows for any current epoch.
 * Instants cross into jank as 64-bit milliseconds since the Unix epoch, which
 * are large enough that jank's additions and subtractions on them are 64-bit. */

#include <cerrno>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <fcntl.h>
#include <filesystem>
#include <fstream>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

namespace jktt
{
  inline long long now_ms()
  {
    using namespace std::chrono;
    return duration_cast<milliseconds>(system_clock::now().time_since_epoch()).count();
  }

  inline long long seconds_to_ms(long long const seconds)
  {
    return seconds * 1000;
  }

  /* Days since 1970-01-01 for a proleptic Gregorian date (H. Hinnant). */
  inline long long days_from_civil(long long y, unsigned const m, unsigned const d)
  {
    y -= m <= 2;
    long long const era{ (y >= 0 ? y : y - 399) / 400 };
    long long const yoe{ y - era * 400 };
    long long const doy{ (153 * (m > 2 ? m - 3 : m + 9) + 2) / 5 + d - 1 };
    long long const doe{ yoe * 365 + yoe / 4 - yoe / 100 + doy };
    return era * 146097 + doe - 719468;
  }

  struct parsed_time
  {
    bool ok{ false };
    long long ms{ 0 };
  };

  /* RFC 3339 and the variants Kimai emits: `2026-01-02T03:04:05Z`,
   * `...05.123+02:00`, `...05+0200`, and `2026-01-02 03:04:05` (UTC). */
  inline parsed_time parse_timestamp(std::string const &text)
  {
    parsed_time r;
    char const *p{ text.c_str() };
    while(*p == ' ' || *p == '\t') ++p;
    auto digits = [&](int const n, long long &out) {
      out = 0;
      for(int i{}; i < n; ++i, ++p)
      {
        if(*p < '0' || *p > '9') return false;
        out = out * 10 + (*p - '0');
      }
      return true;
    };
    auto expect = [&](char const c) { return *p == c ? (++p, true) : false; };
    long long y, mo, d, h, mi, s, frac_ms{ 0 }, offset_s{ 0 };
    if(!digits(4, y) || !expect('-') || !digits(2, mo) || !expect('-') || !digits(2, d))
      return r;
    if(*p != 'T' && *p != 't' && *p != ' ') return r;
    ++p;
    if(!digits(2, h) || !expect(':') || !digits(2, mi) || !expect(':') || !digits(2, s))
      return r;
    if(*p == '.')
    {
      ++p;
      int n{ 0 };
      while(*p >= '0' && *p <= '9')
      {
        if(n < 3) frac_ms = frac_ms * 10 + (*p - '0');
        ++n;
        ++p;
      }
      if(n == 0) return r;
      for(; n < 3; ++n) frac_ms *= 10;
    }
    if(*p == 'Z' || *p == 'z') ++p;
    else if(*p == '+' || *p == '-')
    {
      int const sign{ *p == '-' ? -1 : 1 };
      ++p;
      long long oh, om;
      if(!digits(2, oh)) return r;
      expect(':');
      if(!digits(2, om)) return r;
      offset_s = sign * (oh * 3600 + om * 60);
    }
    while(*p == ' ' || *p == '\t') ++p;
    if(*p || mo < 1 || mo > 12 || d < 1 || d > 31 || h > 23 || mi > 59 || s > 60) return r;
    long long const seconds{ days_from_civil(y, mo, d) * 86400 + h * 3600 + mi * 60 + s - offset_s };
    r.ok = true;
    r.ms = seconds * 1000 + frac_ms;
    return r;
  }

  inline std::tm utc_tm(long long const ms, int const offset_seconds)
  {
    long long seconds{ ms / 1000 };
    if(ms % 1000 < 0) --seconds;
    std::time_t const t{ static_cast<std::time_t>(seconds + offset_seconds) };
    std::tm tm{};
    gmtime_r(&t, &tm);
    return tm;
  }

  /* `2026-01-02T03:04:05Z`; with `fraction`, `.123` when the milliseconds are
   * not zero. A non-zero offset is written as `+02:00`. */
  inline std::string format_timestamp(long long const ms, int const offset_seconds, bool const fraction)
  {
    auto const tm{ utc_tm(ms, offset_seconds) };
    char buffer[64];
    auto n{ std::snprintf(buffer, sizeof buffer, "%04d-%02d-%02dT%02d:%02d:%02d",
                          tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday,
                          tm.tm_hour, tm.tm_min, tm.tm_sec) };
    long long const millis{ ((ms % 1000) + 1000) % 1000 };
    if(fraction && millis) n += std::snprintf(buffer + n, sizeof buffer - n, ".%03lld", millis);
    if(offset_seconds == 0) std::snprintf(buffer + n, sizeof buffer - n, "Z");
    else
    {
      int const a{ offset_seconds < 0 ? -offset_seconds : offset_seconds };
      std::snprintf(buffer + n, sizeof buffer - n, "%c%02d:%02d",
                    offset_seconds < 0 ? '-' : '+', a / 3600, a / 60 % 60);
    }
    return buffer;
  }

  /* The local zone's offset (TZ, /etc/localtime) at an instant, in seconds. */
  inline int local_offset(long long const ms)
  {
    std::time_t const t{ static_cast<std::time_t>(ms / 1000) };
    std::tm tm{};
    localtime_r(&t, &tm);
    return static_cast<int>(tm.tm_gmtoff);
  }

  /* Start of the local day containing ms, plus `days` days, as an instant.
   * Like Go's time.Date, the next day's start may be 23 or 25 hours away. */
  inline long long local_day_start(long long const ms, int const days)
  {
    std::time_t const t{ static_cast<std::time_t>(ms / 1000) };
    std::tm tm{};
    localtime_r(&t, &tm);
    tm.tm_hour = tm.tm_min = tm.tm_sec = 0;
    tm.tm_mday += days;
    tm.tm_isdst = -1;
    return static_cast<long long>(std::mktime(&tm)) * 1000;
  }

  /* The same for a fixed offset east of UTC. */
  inline long long fixed_day_start(long long const ms, int const offset_seconds, int const days)
  {
    auto const tm{ utc_tm(ms, offset_seconds) };
    long long const day{ days_from_civil(tm.tm_year + 1900, tm.tm_mon + 1, tm.tm_mday) + days };
    return (day * 86400 - offset_seconds) * 1000;
  }

  /* Wall-clock text at ms + offset: kind 0 is `2006-01-02 15:04` (CLI list),
   * kind 1 `Mon Jan 02, 3:04 PM` (desktop entries). */
  inline std::string format_civil(long long const ms, int const offset_seconds, int const kind)
  {
    auto const tm{ utc_tm(ms, offset_seconds) };
    char buffer[64];
    if(kind == 0) std::strftime(buffer, sizeof buffer, "%Y-%m-%d %H:%M", &tm);
    else
    {
      char date[32];
      std::strftime(date, sizeof date, "%a %b %d", &tm);
      int const hour12{ tm.tm_hour % 12 == 0 ? 12 : tm.tm_hour % 12 };
      std::snprintf(buffer, sizeof buffer, "%s, %d:%02d %s", date, hour12, tm.tm_min,
                    tm.tm_hour < 12 ? "AM" : "PM");
    }
    return buffer;
  }

  /* `HH:MM:SS` of a non-negative millisecond duration. */
  inline std::string format_clock(long long ms)
  {
    if(ms < 0) ms = 0;
    long long const s{ ms / 1000 };
    char buffer[32];
    std::snprintf(buffer, sizeof buffer, "%02lld:%02lld:%02lld", s / 3600, s / 60 % 60, s % 60);
    return buffer;
  }

  /* Percent-encodes everything but RFC 3986's unreserved characters, byte by
   * byte (jank strings index bytes, so this is done here). */
  inline std::string url_escape(std::string const &text)
  {
    static char const hex[]{ "0123456789ABCDEF" };
    std::string out;
    for(unsigned char const c : text)
    {
      if((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
         || c == '-' || c == '.' || c == '_' || c == '~')
        out += static_cast<char>(c);
      else
      {
        out += '%';
        out += hex[c >> 4];
        out += hex[c & 15];
      }
    }
    return out;
  }

  /* stream 1 is stdout, 2 stderr; written and flushed (jank's flush is not
   * ported yet). */
  inline void write_stream(int const stream, std::string const &text)
  {
    auto * const file{ stream == 2 ? stderr : stdout };
    std::fwrite(text.data(), 1, text.size(), file);
    std::fflush(file);
  }

  inline bool env_has(std::string const &name)
  {
    return std::getenv(name.c_str()) != nullptr;
  }

  inline std::string env_get(std::string const &name)
  {
    char const * const value{ std::getenv(name.c_str()) };
    return value ? value : "";
  }

  inline bool file_exists(std::string const &path)
  {
    std::error_code ec;
    return std::filesystem::is_regular_file(path, ec);
  }

  /* Writes through a same-directory temporary file, syncs it, renames it over
   * `path` and leaves mode 0600; the directory is created with mode 0700.
   * Returns an error message, empty on success. */
  inline std::string write_private(std::string const &path, std::string const &data)
  {
    std::filesystem::path const target{ path };
    std::error_code ec;
    auto const dir{ target.parent_path() };
    if(!dir.empty() && !std::filesystem::is_directory(dir, ec))
    {
      std::filesystem::create_directories(dir, ec);
      if(ec) return "create configuration directory: " + ec.message();
      ::chmod(dir.c_str(), 0700);
    }
    std::string temp{ path + ".tmp.XXXXXX" };
    {
      int const fd{ ::mkstemp(temp.data()) };
      if(fd < 0) return "create temporary configuration: " + std::string{ std::strerror(errno) };
      size_t offset{};
      int error{};
      while(offset < data.size())
      {
        auto n = ::write(fd, data.data() + offset, data.size() - offset);
        if(n < 0 && errno == EINTR) continue;
        if(n <= 0) { error = n < 0 ? errno : EIO; break; }
        offset += n;
      }
      if(!error && ::fsync(fd) != 0) error = errno;
      if(::close(fd) != 0 && !error) error = errno;
      if(error)
      {
        ::unlink(temp.c_str());
        return "write temporary configuration: " + std::string{ std::strerror(error) };
      }
    }
    if(::rename(temp.c_str(), path.c_str()) != 0)
    {
      auto message = "replace configuration: " + std::string{ std::strerror(errno) };
      ::unlink(temp.c_str());
      return message;
    }
    return "";
  }

  inline int file_mode(std::string const &path)
  {
    struct stat st{};
    return ::stat(path.c_str(), &st) == 0 ? static_cast<int>(st.st_mode & 0777) : -1;
  }
}
