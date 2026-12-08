/*___INFO__MARK_BEGIN__*/
/*************************************************************************
 *
 *  The Contents of this file are made available subject to the terms of
 *  the Sun Industry Standards Source License Version 1.2
 *
 *  Sun Microsystems Inc., March, 2001
 *
 *
 *  Sun Industry Standards Source License Version 1.2
 *  =================================================
 *  The contents of this file are subject to the Sun Industry Standards
 *  Source License Version 1.2 (the "License"); You may not use this file
 *  except in compliance with the License. You may obtain a copy of the
 *  License at http://gridengine.sunsource.net/Gridengine_SISSL_license.html
 *
 *  Software provided under this License is provided on an "AS IS" basis,
 *  WITHOUT WARRANTY OF ANY KIND, EITHER EXPRESSED OR IMPLIED, INCLUDING,
 *  WITHOUT LIMITATION, WARRANTIES THAT THE SOFTWARE IS FREE OF DEFECTS,
 *  MERCHANTABLE, FIT FOR A PARTICULAR PURPOSE, OR NON-INFRINGING.
 *  See the License for the specific provisions governing your rights and
 *  obligations concerning the Software.
 *
 *   The Initial Developer of the Original Code is: Sun Microsystems, Inc.
 *
 *   Copyright: 2001 by Sun Microsystems, Inc.
 *
 *   All Rights Reserved.
 *
 ************************************************************************/
/*___INFO__MARK_END__*/
#ifndef __SGE_HWLOC_PLPA_COMPAT_H
#define __SGE_HWLOC_PLPA_COMPAT_H

/*
 * Rocky Linux 9 port: PLPA -> hwloc compatibility layer
 * =====================================================
 *
 * Grid Engine's core binding and topology code (libs/uti/sge_binding_hlp.c,
 * daemons/shepherd/shepherd_binding.c, utilbin/loadcheck.c) was written
 * against PLPA 1.x (Portable Linux Processor Affinity). PLPA was
 * discontinued in 2009 in favour of hwloc and is not packaged for Rocky
 * Linux 9; hwloc 2.x is (hwloc, hwloc-devel).
 *
 * This header provides the PLPA functions, types and macros Grid Engine
 * uses, implemented with hwloc (topology) and sched_setaffinity(2)
 * (binding). It is found instead of the real <plpa.h> through the include
 * path set by aimk, so the Grid Engine sources stay unchanged.
 *
 *   PLPA                            hwloc / Linux
 *   ------------------------------  ----------------------------------------
 *   plpa_api_probe                  hwloc topology could be loaded
 *   plpa_have_topology_information  topology has at least one PU
 *   plpa_get_processor_data         number of PUs, max. PU os_index
 *   plpa_get_socket_info            HWLOC_OBJ_PACKAGE count / max id
 *   plpa_get_socket_id              package by logical index -> id
 *   plpa_get_core_info              HWLOC_OBJ_CORE objects in a package
 *   plpa_get_core_id                core by logical index in package -> id
 *   plpa_map_to_processor_id        first PU of (package, core)
 *   plpa_map_to_socket_core         PU -> ancestor core and package
 *   plpa_cpu_set_t, PLPA_CPU_*      cpu_set_t, CPU_ZERO/CPU_SET
 *   plpa_sched_setaffinity          sched_setaffinity(2)
 *
 * Socket and core "ids" are the hwloc os_index values when the kernel
 * reports them, otherwise the hwloc logical index. Machines without a
 * package object are treated as one socket.
 *
 * All functions are static: every translation unit that includes this
 * header loads the topology once on first use.
 */

#ifndef _GNU_SOURCE
#  define _GNU_SOURCE
#endif
#include <sched.h>
#include <sys/types.h>
#include <hwloc.h>

typedef enum {
   PLPA_PROBE_OK = 0,
   PLPA_PROBE_NOT_SUPPORTED,
   PLPA_PROBE_UNSET
} plpa_api_type_t;

typedef enum {
   PLPA_COUNT_ALL = 0,
   PLPA_COUNT_ONLINE,
   PLPA_COUNT_OFFLINE
} plpa_count_specification_t;

typedef cpu_set_t plpa_cpu_set_t;
#define PLPA_CPU_ZERO(cpuset)       CPU_ZERO(cpuset)
#define PLPA_CPU_SET(num, cpuset)   CPU_SET((num), (cpuset))
#define PLPA_CPU_CLR(num, cpuset)   CPU_CLR((num), (cpuset))
#define PLPA_CPU_ISSET(num, cpuset) CPU_ISSET((num), (cpuset))

static hwloc_topology_t sge_hwloc_topology = NULL;
static __attribute__((unused)) int sge_hwloc_state = 0;   /* 0 = not loaded, 1 = ok, -1 = failed */

static __attribute__((unused)) int sge_hwloc_init(void)
{
   if (sge_hwloc_state == 0) {
      if (hwloc_topology_init(&sge_hwloc_topology) == 0 &&
          hwloc_topology_load(sge_hwloc_topology) == 0) {
         sge_hwloc_state = 1;
      } else {
         sge_hwloc_state = -1;
      }
   }
   return sge_hwloc_state == 1 ? 0 : -1;
}

static __attribute__((unused)) int sge_hwloc_obj_id(hwloc_obj_t obj)
{
   return obj->os_index != HWLOC_UNKNOWN_INDEX ? (int)obj->os_index
                                               : (int)obj->logical_index;
}

/* number of sockets; 0 packages means "whole machine is one socket" */
static __attribute__((unused)) int sge_hwloc_nsockets(void)
{
   int n = hwloc_get_nbobjs_by_type(sge_hwloc_topology, HWLOC_OBJ_PACKAGE);
   return n > 0 ? n : 1;
}

static __attribute__((unused)) hwloc_obj_t sge_hwloc_socket_by_index(int idx)
{
   if (hwloc_get_nbobjs_by_type(sge_hwloc_topology, HWLOC_OBJ_PACKAGE) <= 0) {
      return idx == 0 ? hwloc_get_root_obj(sge_hwloc_topology) : NULL;
   }
   return hwloc_get_obj_by_type(sge_hwloc_topology, HWLOC_OBJ_PACKAGE, idx);
}

static __attribute__((unused)) hwloc_obj_t sge_hwloc_socket_by_id(int socket_id)
{
   int i, n = sge_hwloc_nsockets();
   for (i = 0; i < n; i++) {
      hwloc_obj_t s = sge_hwloc_socket_by_index(i);
      if (s != NULL && (s->type != HWLOC_OBJ_PACKAGE || sge_hwloc_obj_id(s) == socket_id)) {
         return s;
      }
   }
   return NULL;
}

static __attribute__((unused)) hwloc_obj_t sge_hwloc_core_in_socket(hwloc_obj_t socket, int idx)
{
   return hwloc_get_obj_inside_cpuset_by_type(sge_hwloc_topology, socket->cpuset,
                                              HWLOC_OBJ_CORE, idx);
}

static __attribute__((unused)) int plpa_api_probe(plpa_api_type_t *api_type)
{
   if (api_type == NULL) {
      return -1;
   }
   *api_type = (sge_hwloc_init() == 0) ? PLPA_PROBE_OK : PLPA_PROBE_NOT_SUPPORTED;
   return 0;
}

static __attribute__((unused)) int plpa_have_topology_information(int *supported)
{
   if (supported == NULL) {
      return -1;
   }
   *supported = (sge_hwloc_init() == 0 &&
                 hwloc_get_nbobjs_by_type(sge_hwloc_topology, HWLOC_OBJ_PU) > 0) ? 1 : 0;
   return 0;
}

static __attribute__((unused)) int plpa_get_processor_data(plpa_count_specification_t count_spec,
                                   int *num_processors, int *max_processor_id)
{
   int i, n, max_id = -1;
   (void) count_spec;   /* hwloc lists the online (allowed) PUs */
   if (num_processors == NULL || max_processor_id == NULL || sge_hwloc_init() != 0) {
      return -1;
   }
   n = hwloc_get_nbobjs_by_type(sge_hwloc_topology, HWLOC_OBJ_PU);
   for (i = 0; i < n; i++) {
      hwloc_obj_t pu = hwloc_get_obj_by_type(sge_hwloc_topology, HWLOC_OBJ_PU, i);
      if (pu != NULL && (int)pu->os_index > max_id) {
         max_id = (int)pu->os_index;
      }
   }
   *num_processors = n;
   *max_processor_id = max_id;
   return 0;
}

static __attribute__((unused)) int plpa_get_socket_info(int *num_sockets, int *max_socket_id)
{
   int i, n, max_id = -1;
   if (num_sockets == NULL || max_socket_id == NULL || sge_hwloc_init() != 0) {
      return -1;
   }
   n = sge_hwloc_nsockets();
   for (i = 0; i < n; i++) {
      hwloc_obj_t s = sge_hwloc_socket_by_index(i);
      int id = (s != NULL && s->type == HWLOC_OBJ_PACKAGE) ? sge_hwloc_obj_id(s) : 0;
      if (id > max_id) {
         max_id = id;
      }
   }
   *num_sockets = n;
   *max_socket_id = max_id;
   return 0;
}

static __attribute__((unused)) int plpa_get_socket_id(int socket_num, int *socket_id)
{
   hwloc_obj_t s;
   if (socket_id == NULL || sge_hwloc_init() != 0 ||
       (s = sge_hwloc_socket_by_index(socket_num)) == NULL) {
      return -1;
   }
   *socket_id = (s->type == HWLOC_OBJ_PACKAGE) ? sge_hwloc_obj_id(s) : 0;
   return 0;
}

static __attribute__((unused)) int plpa_get_core_info(int socket_id, int *num_cores, int *max_core_id)
{
   hwloc_obj_t s;
   int i, n, max_id = -1;
   if (num_cores == NULL || max_core_id == NULL || sge_hwloc_init() != 0 ||
       (s = sge_hwloc_socket_by_id(socket_id)) == NULL) {
      return -1;
   }
   n = hwloc_get_nbobjs_inside_cpuset_by_type(sge_hwloc_topology, s->cpuset, HWLOC_OBJ_CORE);
   for (i = 0; i < n; i++) {
      int id = sge_hwloc_obj_id(sge_hwloc_core_in_socket(s, i));
      if (id > max_id) {
         max_id = id;
      }
   }
   *num_cores = n;
   *max_core_id = max_id;
   return 0;
}

static __attribute__((unused)) int plpa_get_core_id(int socket_id, int core_num, int *core_id)
{
   hwloc_obj_t s, c;
   if (core_id == NULL || sge_hwloc_init() != 0 ||
       (s = sge_hwloc_socket_by_id(socket_id)) == NULL ||
       (c = sge_hwloc_core_in_socket(s, core_num)) == NULL) {
      return -1;
   }
   *core_id = sge_hwloc_obj_id(c);
   return 0;
}

static __attribute__((unused)) hwloc_obj_t sge_hwloc_core_by_id(hwloc_obj_t s, int core_id)
{
   int i, n = hwloc_get_nbobjs_inside_cpuset_by_type(sge_hwloc_topology, s->cpuset, HWLOC_OBJ_CORE);
   for (i = 0; i < n; i++) {
      hwloc_obj_t c = sge_hwloc_core_in_socket(s, i);
      if (c != NULL && sge_hwloc_obj_id(c) == core_id) {
         return c;
      }
   }
   return NULL;
}

static __attribute__((unused)) int plpa_map_to_processor_id(int socket_id, int core_id, int *processor_id)
{
   hwloc_obj_t s, c, pu;
   if (processor_id == NULL || sge_hwloc_init() != 0 ||
       (s = sge_hwloc_socket_by_id(socket_id)) == NULL ||
       (c = sge_hwloc_core_by_id(s, core_id)) == NULL ||
       (pu = hwloc_get_obj_inside_cpuset_by_type(sge_hwloc_topology, c->cpuset, HWLOC_OBJ_PU, 0)) == NULL) {
      return -1;
   }
   *processor_id = (int)pu->os_index;
   return 0;
}

static __attribute__((unused)) int plpa_map_to_socket_core(int processor_id, int *socket_id, int *core_id)
{
   hwloc_obj_t pu, c, s;
   if (socket_id == NULL || core_id == NULL || sge_hwloc_init() != 0 ||
       (pu = hwloc_get_pu_obj_by_os_index(sge_hwloc_topology, (unsigned)processor_id)) == NULL ||
       (c = hwloc_get_ancestor_obj_by_type(sge_hwloc_topology, HWLOC_OBJ_CORE, pu)) == NULL) {
      return -1;
   }
   s = hwloc_get_ancestor_obj_by_type(sge_hwloc_topology, HWLOC_OBJ_PACKAGE, pu);
   *socket_id = (s != NULL) ? sge_hwloc_obj_id(s) : 0;
   *core_id = sge_hwloc_obj_id(c);
   return 0;
}

static __attribute__((unused)) int plpa_sched_setaffinity(pid_t pid, size_t cpusetsize, const plpa_cpu_set_t *cpuset)
{
   return sched_setaffinity(pid, cpusetsize, cpuset) == 0 ? 0 : -1;
}

#endif /* __SGE_HWLOC_PLPA_COMPAT_H */
