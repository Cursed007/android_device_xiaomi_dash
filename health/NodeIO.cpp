// SPDX-License-Identifier: Apache-2.0

#include "NodeIO.h"

#include <cerrno>
#include <cstddef>
#include <fcntl.h>
#include <system_error>
#include <unistd.h>

namespace dash::health {
namespace {

constexpr std::size_t kMaxReadBytes = 512;

template <typename Operation>
auto retryOnInterrupt(Operation operation) {
    auto result = operation();
    while (result == -1 && errno == EINTR) {
        result = operation();
    }
    return result;
}

std::string nodeError(const char* operation, const std::string& path, int errorNumber) {
    return std::string(operation) + " " + path + ": " +
           std::error_code(errorNumber, std::generic_category()).message();
}

}  // namespace

bool PosixNodeIO::read(const std::string& path, std::string* value, std::string* error) {
    const int fd = retryOnInterrupt([&] { return open(path.c_str(), O_RDONLY | O_CLOEXEC); });
    if (fd < 0) {
        *error = nodeError("Open for reading", path, errno);
        return false;
    }

    char buffer[kMaxReadBytes + 1];
    std::size_t length = 0;
    ssize_t bytesRead = 0;
    while (length < sizeof(buffer)) {
        bytesRead = retryOnInterrupt(
                [&] { return ::read(fd, buffer + length, sizeof(buffer) - length); });
        if (bytesRead <= 0) {
            break;
        }
        length += static_cast<std::size_t>(bytesRead);
    }
    const int errorNumber = errno;
    close(fd);

    if (bytesRead < 0) {
        *error = nodeError("Read", path, errorNumber);
        return false;
    }
    if (length > kMaxReadBytes) {
        *error = "Node content exceeds maximum read size: " + path;
        return false;
    }
    value->assign(buffer, length);
    error->clear();
    return true;
}

bool PosixNodeIO::write(const std::string& path, const std::string& value, std::string* error) {
    const int fd = retryOnInterrupt([&] { return open(path.c_str(), O_WRONLY | O_CLOEXEC); });
    if (fd < 0) {
        *error = nodeError("Open for writing", path, errno);
        return false;
    }

    // Sysfs treats each write as a command. Never send the rest of a short write.
    const ssize_t written = retryOnInterrupt([&] { return ::write(fd, value.data(), value.size()); });
    const int errorNumber = errno;
    close(fd);

    if (written < 0) {
        *error = nodeError("Write", path, errorNumber);
        return false;
    }
    if (static_cast<std::size_t>(written) != value.size()) {
        *error = "Short write to " + path;
        return false;
    }
    error->clear();
    return true;
}

}  // namespace dash::health
