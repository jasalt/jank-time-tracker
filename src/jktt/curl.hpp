#pragma once

/* One HTTP exchange through libcurl, for jktt.curl. A fresh handle per request:
 * nothing is pooled, so a connection the server closed is never reused. */

#include <curl/curl.h>
#include <string>

namespace jktt
{
  struct http_response
  {
    long status{ 0 };
    std::string body;
    /* Empty unless the exchange itself failed (DNS, TLS, timeout...). */
    std::string error;
  };

  inline constexpr size_t max_response_bytes{ 8u << 20 };

  inline size_t http_collect(char * const data, size_t const size, size_t const n, void * const out)
  {
    auto &body{ *static_cast<std::string *>(out) };
    if(body.size() + size * n > max_response_bytes) return 0;
    body.append(data, size * n);
    return size * n;
  }

  /* `headers` holds one `Name: value` per line. */
  inline http_response http_send(std::string const &method, std::string const &url,
                                 std::string const &headers, bool const has_body,
                                 std::string const &body, long const timeout_seconds)
  {
    http_response r;
    CURL * const curl{ curl_easy_init() };
    if(!curl)
    {
      r.error = "cannot create a libcurl handle";
      return r;
    }
    curl_slist *list{ nullptr };
    for(size_t start{ 0 }; start < headers.size();)
    {
      auto const end{ headers.find('\n', start) };
      auto const line{ headers.substr(start, end == std::string::npos ? std::string::npos : end - start) };
      if(!line.empty()) list = curl_slist_append(list, line.c_str());
      start = end == std::string::npos ? headers.size() : end + 1;
    }
    char error_buffer[CURL_ERROR_SIZE]{};
    curl_easy_setopt(curl, CURLOPT_URL, url.c_str());
    curl_easy_setopt(curl, CURLOPT_CUSTOMREQUEST, method.c_str());
    curl_easy_setopt(curl, CURLOPT_HTTPHEADER, list);
    curl_easy_setopt(curl, CURLOPT_USERAGENT, "jktt/0.1");
    curl_easy_setopt(curl, CURLOPT_TIMEOUT, timeout_seconds);
    curl_easy_setopt(curl, CURLOPT_NOSIGNAL, 1L);
    curl_easy_setopt(curl, CURLOPT_ERRORBUFFER, error_buffer);
    curl_easy_setopt(curl, CURLOPT_WRITEFUNCTION, http_collect);
    curl_easy_setopt(curl, CURLOPT_WRITEDATA, &r.body);
    if(has_body)
    {
      curl_easy_setopt(curl, CURLOPT_POSTFIELDS, body.c_str());
      curl_easy_setopt(curl, CURLOPT_POSTFIELDSIZE_LARGE, static_cast<curl_off_t>(body.size()));
    }
    if(auto const code{ curl_easy_perform(curl) }; code != CURLE_OK)
    {
      r.error = *error_buffer ? error_buffer : curl_easy_strerror(code);
      if(code == CURLE_WRITE_ERROR) r.error = "response exceeds 8 MiB";
    }
    else curl_easy_getinfo(curl, CURLINFO_RESPONSE_CODE, &r.status);
    curl_slist_free_all(list);
    curl_easy_cleanup(curl);
    return r;
  }
}
