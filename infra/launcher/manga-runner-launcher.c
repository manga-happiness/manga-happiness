/*
 * manga-runner-launcher: starts the runner or solver under the fixed runner identity.
 *
 * Installed with the file capabilities cap_setuid,cap_setgid,cap_kill and executable only by the
 * application group. It can switch to exactly one identity (RUNNER_UID/RUNNER_GID plus the
 * package-store group), so it can never become root or any other user. It then:
 *   1. forks;
 *   2. the child drops supplementary groups, switches gid and uid, drops every capability,
 *      rebuilds the environment from the variables it allows (never MANGA_SECRETS_KEY), sets
 *      PR_SET_PDEATHSIG (after setuid, which clears it) and execs the program;
 *   3. the parent stays the application user (so the backend can kill it), keeps only CAP_KILL,
 *      forwards termination signals, waits and exits with the child's status.
 * Killing the launcher (the backend's child) kills the runner through PDEATHSIG. The kernel sends
 * that signal with the dying parent's credentials, and a process of another UID may only signal
 * the runner with CAP_KILL: without it, both PDEATHSIG and the forwarded signals are silently
 * refused. The parent uses CAP_KILL only on its own child.
 *
 * Exit 78 (EX_CONFIG) means the container forbids the identity switch, typically because of
 * `no-new-privileges`; the backend reports it as a clear start failure.
 *
 * MIT License. Part of Manga Happiness.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <grp.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>
#include <linux/capability.h>
#include <sys/syscall.h>

#ifndef RUNNER_UID
#define RUNNER_UID 10002
#endif
#ifndef RUNNER_GID
#define RUNNER_GID 10002
#endif
#ifndef PACKAGES_GID
#define PACKAGES_GID 10003
#endif

#define EX_NO_PRIVILEGES 78
#define EX_USAGE_ERROR 64

static pid_t child = -1;

static void forward(int signal_number) {
  if (child > 0) {
    kill(child, signal_number);
  }
}

static int allowed(const char *entry) {
  static const char *exact[] = {"PATH=", "HOME=", "TZ=", "LANG=", "LC_ALL=", "NODE_OPTIONS=", "PLAYWRIGHT_BROWSERS_PATH=", NULL};

  if (strncmp(entry, "MANGA_SECRETS_KEY=", 18) == 0) {
    return 0;
  }

  for (int index = 0; exact[index]; index++) {
    if (strncmp(entry, exact[index], strlen(exact[index])) == 0) {
      return 1;
    }
  }

  return strncmp(entry, "MANGA_", 6) == 0;
}

/* Keeps only the capabilities in [mask] (CAP_KILL or none): reducing capabilities is always allowed. */
static int keep_capabilities(__u32 mask) {
  struct __user_cap_header_struct header = {_LINUX_CAPABILITY_VERSION_3, 0};
  struct __user_cap_data_struct data[2];

  memset(data, 0, sizeof(data));
  data[0].effective = mask;
  data[0].permitted = mask;

  return (int)syscall(SYS_capset, &header, data);
}

static int capabilities_are(__u32 mask) {
  struct __user_cap_header_struct header = {_LINUX_CAPABILITY_VERSION_3, 0};
  struct __user_cap_data_struct data[2];

  if (syscall(SYS_capget, &header, data) != 0) {
    return 0;
  }

  return data[0].effective == mask && data[0].permitted == mask && data[0].inheritable == 0 && data[1].effective == 0 &&
         data[1].permitted == 0 && data[1].inheritable == 0;
}

int main(int argc, char **argv, char **environment) {
  if (argc < 2 || argv[1][0] != '/') {
    fprintf(stderr, "usage: manga-runner-launcher /absolute/program [arguments...]\n");
    return EX_USAGE_ERROR;
  }

  if (prctl(PR_GET_NO_NEW_PRIVS, 0, 0, 0, 0) == 1) {
    fprintf(stderr, "manga-runner-launcher: no-new-privileges is set; the runner cannot switch to its own user\n");
    return EX_NO_PRIVILEGES;
  }

  child = fork();

  if (child < 0) {
    return 71;
  }

  if (child == 0) {
    gid_t groups[] = {RUNNER_GID, PACKAGES_GID};
    pid_t parent = getppid();

    if (setgroups(2, groups) != 0 || setresgid(RUNNER_GID, RUNNER_GID, RUNNER_GID) != 0 ||
        setresuid(RUNNER_UID, RUNNER_UID, RUNNER_UID) != 0) {
      fprintf(stderr, "manga-runner-launcher: switching to the runner user failed (%s); is no-new-privileges set?\n", strerror(errno));
      _exit(EX_NO_PRIVILEGES);
    }

    if (keep_capabilities(0) != 0 || !capabilities_are(0) || getuid() != RUNNER_UID || geteuid() != RUNNER_UID) {
      fprintf(stderr, "manga-runner-launcher: capabilities were not dropped\n");
      _exit(EX_NO_PRIVILEGES);
    }

    /* Keep only allowed variables, copied before the environment is cleared. */
    size_t count = 0;

    for (char **entry = environment; *entry; entry++) {
      count++;
    }

    char **kept = calloc(count + 1, sizeof(char *));
    size_t used = 0;

    if (!kept) {
      _exit(71);
    }

    for (char **entry = environment; *entry; entry++) {
      if (allowed(*entry)) {
        kept[used++] = strdup(*entry);
      }
    }

    clearenv();

    for (size_t index = 0; index < used; index++) {
      putenv(kept[index]);
    }

    umask(077);
    /* setuid clears the parent-death signal, so it is set afterwards. */
    prctl(PR_SET_PDEATHSIG, SIGKILL, 0, 0, 0);

    if (getppid() != parent) {
      _exit(1);
    }

    execv(argv[1], &argv[1]);
    fprintf(stderr, "manga-runner-launcher: exec failed (%s)\n", strerror(errno));
    _exit(127);
  }

  /*
   * The parent stays the application user, so the backend can always kill it. It keeps only
   * CAP_KILL, which its PDEATHSIG and forwarded signals need to reach the runner's UID.
   */
  if (keep_capabilities(CAP_TO_MASK(CAP_KILL)) != 0 || !capabilities_are(CAP_TO_MASK(CAP_KILL))) {
    kill(child, SIGKILL);
    return EX_NO_PRIVILEGES;
  }

  prctl(PR_SET_PDEATHSIG, SIGKILL, 0, 0, 0);

  signal(SIGTERM, forward);
  signal(SIGINT, forward);
  signal(SIGHUP, forward);
  int status = 0;

  while (waitpid(child, &status, 0) < 0) {
    if (errno != EINTR) {
      return 1;
    }
  }

  if (WIFSIGNALED(status)) {
    return 128 + WTERMSIG(status);
  }

  return WEXITSTATUS(status);
}
