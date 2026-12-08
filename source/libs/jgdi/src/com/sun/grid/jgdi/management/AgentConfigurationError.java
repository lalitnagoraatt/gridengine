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
package com.sun.grid.jgdi.management;

/**
 * Configuration error of the JGDI JMX agent.
 *
 * <p>Rocky Linux 9 / JDK 21 port: replaces the JDK-internal class
 * {@code sun.management.AgentConfigurationError}. That class moved to
 * {@code jdk.internal.agent} in JDK 9 and is not exported by the
 * {@code jdk.management.agent} module, so it cannot be used by
 * application code any more. The error codes and constructors are the same,
 * so {@link ConnectorBootstrap} keeps its structure.</p>
 */
public class AgentConfigurationError extends Error {

    private static final long serialVersionUID = 2009120801L;

    public static final String AGENT_EXCEPTION = "agent.err.exception";
    public static final String INVALID_JMXREMOTE_PORT = "agent.err.invalid.jmxremote.port";
    public static final String PASSWORD_FILE_NOT_SET = "agent.err.password.file.notset";
    public static final String PASSWORD_FILE_NOT_READABLE = "agent.err.password.file.not.readable";
    public static final String PASSWORD_FILE_READ_FAILED = "agent.err.password.file.read.failed";
    public static final String PASSWORD_FILE_NOT_FOUND = "agent.err.password.file.notfound";
    public static final String PASSWORD_FILE_ACCESS_NOT_RESTRICTED = "agent.err.password.file.access.notrestricted";
    public static final String ACCESS_FILE_NOT_SET = "agent.err.access.file.notset";
    public static final String ACCESS_FILE_NOT_READABLE = "agent.err.access.file.not.readable";
    public static final String ACCESS_FILE_NOT_FOUND = "agent.err.access.file.notfound";
    public static final String CONNECTOR_SERVER_IO_ERROR = "agent.err.connector.server.io.error";

    private final String error;
    private final String[] params;

    public AgentConfigurationError(String error, String... params) {
        super(buildMessage(error, params));
        this.error = error;
        this.params = params;
    }

    public AgentConfigurationError(String error, Throwable cause, String... params) {
        super(buildMessage(error, params), cause);
        this.error = error;
        this.params = params;
    }

    public String getError() {
        return error;
    }

    public String[] getParams() {
        return params.clone();
    }

    private static String buildMessage(String error, String[] params) {
        StringBuilder sb = new StringBuilder(error);
        if (params != null) {
            for (String p : params) {
                sb.append(": ").append(p);
            }
        }
        return sb.toString();
    }
}
