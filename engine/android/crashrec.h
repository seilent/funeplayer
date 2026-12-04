#pragma once
#include <string>

namespace fp::crashrec {

void install();
void scan_open();
void scan_clear();
void arm(const std::string& dir);
bool take(const std::string& dir, std::string& out);
void record_now();

}
