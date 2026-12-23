CXX ?= g++
CXXFLAGS ?= -std=c++20 -O2 -Wall -Wextra -Werror -Iinclude -pthread
all: airmesh-companion
airmesh-companion: src/main.cpp src/server.cpp include/airmesh/frame.hpp include/airmesh/server.hpp
	$(CXX) $(CXXFLAGS) src/main.cpp src/server.cpp -o $@
companion_test: tests/companion_test.cpp src/server.cpp include/airmesh/frame.hpp include/airmesh/server.hpp
	$(CXX) $(CXXFLAGS) tests/companion_test.cpp src/server.cpp -o $@
test: companion_test
	./companion_test
clean:
	rm -f airmesh-companion companion_test
.PHONY: all test clean
