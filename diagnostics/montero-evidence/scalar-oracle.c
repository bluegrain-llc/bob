/* Generated fixture oracle: execute retained GPL libmut functions against local
 * read/write stubs. No serial device is opened and no vehicle is contacted. */
#include <stdio.h>
#include <unistd.h>
#include <mut.h>
static unsigned char sample, request;
ssize_t write(int fd, const void *buf, size_t size) {
  (void)fd;
  if (size != 1) return -1;
  request = *(const unsigned char *)buf;
  return 1;
}
ssize_t read(int fd, void *buf, size_t size) {
  (void)fd;
  if (size != 2) return -1;
  ((unsigned char *)buf)[0] = request;
  ((unsigned char *)buf)[1] = sample;
  return 2;
}
int main(void) {
  mut_connection conn = {0};
  const char *names[] = {"rpm", "battery", "timing", "injector_pulse_width"};
  int (*functions[])(mut_connection *, float *) = {MUTRPM, MUTBATTERY, MUTTIMING, MUTIPW};
  puts("[");
  for (int recipe = 0; recipe < 4; recipe++) {
    for (int value = 0; value < 256; value++) {
      float result;
      sample = value;
      if (functions[recipe](&conn, &result)) return 1;
      printf("{\"recipe_id\":\"libmut:%s\",\"request_hex\":\"%02X\",\"reply_hex\":\"%02X%02X\",\"expected\":%.9g}%s\n",
             names[recipe], request, request, sample, result, recipe == 3 && value == 255 ? "" : ",");
    }
  }
  puts("]");
  return 0;
}
