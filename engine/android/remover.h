#pragma once
#include <cstdint>
#include <string>

namespace fp {

enum class RootAccess : uint8_t { Write, ReadOnly, NoGrant };

class Remover {
public:
    virtual ~Remover() = default;
    virtual RootAccess access(const std::string& root) const = 0;
    virtual int unlink(const std::string& path, int64_t size) const = 0;
    virtual void release() const = 0;
};

}
