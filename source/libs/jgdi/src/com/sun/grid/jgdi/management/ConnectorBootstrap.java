/*
 * Copyright 2003-2005 Sun Microsystems, Inc.  All Rights Reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Sun designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Sun in the LICENSE file that accompanied this code.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Sun Microsystems, Inc., 4150 Network Circle, Santa Clara,
 * CA 95054 USA or visit www.sun.com if you need additional information or
 * have any questions.
 */
package com.sun.grid.jgdi.management;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.UnknownHostException;
import java.rmi.AlreadyBoundException;
import java.rmi.NoSuchObjectException;
import java.rmi.NotBoundException;
import java.rmi.Remote;
import java.rmi.RemoteException;
import java.rmi.registry.Registry;
import java.rmi.server.RMIClientSocketFactory;
import java.rmi.server.RMIServerSocketFactory;
import java.rmi.server.UnicastRemoteObject;
import java.security.Principal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.StringTokenizer;
import java.lang.management.ManagementFactory;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.management.MBeanServer;
import javax.management.remote.JMXAuthenticator;
import javax.management.remote.JMXConnectorServer;
import javax.management.remote.JMXConnectorServerFactory;
import javax.management.remote.JMXServiceURL;
import javax.management.remote.rmi.RMIConnectorServer;
import javax.rmi.ssl.SslRMIClientSocketFactory;
import javax.security.auth.Subject;
import java.rmi.registry.LocateRegistry;
// Rocky Linux 9 / JDK 21 port: the JDK-internal classes this file used
// (sun.rmi.server.UnicastServerRef[2], sun.management.Agent,
// sun.management.AgentConfigurationError, sun.management.FileSystem,
// com.sun.jmx.remote.internal.RMIExporter,
// com.sun.jmx.remote.security.JMXPluggableAuthenticator) are encapsulated
// in JDK 9+ modules and are replaced with public APIs below.
import static com.sun.grid.jgdi.management.AgentConfigurationError.*;
import java.io.FileNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import javax.management.remote.JMXPrincipal;
import javax.management.remote.rmi.RMIJRMPServerImpl;
import javax.management.remote.rmi.RMIServerImpl;
import javax.security.auth.callback.Callback;
import javax.security.auth.callback.CallbackHandler;
import javax.security.auth.callback.NameCallback;
import javax.security.auth.callback.PasswordCallback;
import javax.security.auth.callback.UnsupportedCallbackException;
import javax.security.auth.login.LoginContext;
import javax.security.auth.login.LoginException;

/**
 * This class initializes and starts a customized RMIConnectorServer for JSR 163 
 * JMX Monitoring.
 **/
public final class ConnectorBootstrap {

    private final static Logger log = Logger.getLogger(ConnectorBootstrap.class.getName());
    static private Registry registry;

    /**
     * Default values for JMX configuration properties.
     **/
    public static interface DefaultValues {

        public static final String PORT = "0";
        public static final String CONFIG_FILE_NAME = "management.properties";
        public static final String USE_SSL = "true";
        public static final String USE_REGISTRY_SSL = "false";
        public static final String USE_AUTHENTICATION = "true";
        public static final String PASSWORD_FILE_NAME = "jmxremote.password";
        public static final String ACCESS_FILE_NAME = "jmxremote.access";
        public static final String SSL_NEED_CLIENT_AUTH = "false";
    }

    /**
     * Names of JMX configuration properties.
     **/
    public static interface PropertyNames {

        public static final String PORT = "com.sun.grid.jgdi.management.jmxremote.port";
        public static final String CONFIG_FILE_NAME = "com.sun.grid.jgdi.management.config.file";
        public static final String USE_SSL = "com.sun.grid.jgdi.management.jmxremote.ssl";
        public static final String USE_REGISTRY_SSL = "com.sun.grid.jgdi.management.jmxremote.registry.ssl";
        public static final String USE_AUTHENTICATION = "com.sun.grid.jgdi.management.jmxremote.authenticate";
        public static final String PASSWORD_FILE_NAME = "com.sun.grid.jgdi.management.jmxremote.password.file";
        public static final String ACCESS_FILE_NAME = "com.sun.grid.jgdi.management.jmxremote.access.file";
        public static final String LOGIN_CONFIG_NAME = "com.sun.grid.jgdi.management.jmxremote.login.config";
        public static final String SSL_ENABLED_CIPHER_SUITES = "com.sun.grid.jgdi.management.jmxremote.ssl.enabled.cipher.suites";
        public static final String SSL_ENABLED_PROTOCOLS = "com.sun.grid.jgdi.management.jmxremote.ssl.enabled.protocols";
        public static final String SSL_NEED_CLIENT_AUTH = "com.sun.grid.jgdi.management.jmxremote.ssl.need.client.auth";
        public static final String SSL_SERVER_KEYSTORE = "com.sun.grid.jgdi.management.jmxremote.ssl.serverKeystore";
        public static final String SSL_SERVER_KEYSTORE_PASSWORD = "com.sun.grid.jgdi.management.jmxremote.ssl.serverKeystorePassword";
        public static final String SSL_SERVER_KEYSTORE_PASSWORD_FILE = "com.sun.grid.jgdi.management.jmxremote.ssl.serverKeystorePasswordFile";
    }

    /**
     * The RMI server object of the connector server that is published in
     * our registry as "jmxrmi".
     *
     * <p>Rocky Linux 9 / JDK 21 port: the original code captured this object
     * through the JDK-internal RMIExporter hook and exported it with
     * sun.rmi.server.UnicastServerRef. It is now created explicitly with the
     * public RMIJRMPServerImpl class and passed to RMIConnectorServer, which
     * is the approach the original comment in exportMBeanServer() names as
     * the alternative. The JVM runs inside sge_qmaster, so the RMI objects
     * keeping it alive does not matter; resetRegistry() unexports them.</p>
     */
    private static RMIServerImpl rmiServer;

    /**
     * This JMXAuthenticator wraps authenticateCredentials() and verifies
     * that at least one of the principal names contained in the authenticated
     * Subject is present in the access file.
     */
    private static class AccessFileCheckerAuthenticator implements
            JMXAuthenticator {

        public AccessFileCheckerAuthenticator(Map<String, Object> env)
                throws IOException {
            environment = env;
            accessFile = (String) env.get("jmx.remote.x.access.file");
            properties = propertiesFromFile(accessFile);
        }

        public Subject authenticate(Object credentials) {
            final Subject subject = authenticateCredentials(environment, credentials);
            checkAccessFileEntries(subject);
            return subject;
        }

        private void checkAccessFileEntries(Subject subject) {
            if (subject == null) {
                throw new SecurityException(
                        "Access denied! No matching entries found in " + "the access file [" + accessFile + "] as the " + "authenticated Subject is null");
            }
            final Set principals = subject.getPrincipals();
            for (Iterator i = principals.iterator(); i.hasNext();) {
                final Principal p = (Principal) i.next();
                if (properties.containsKey(p.getName())) {
                    return;
                }
            }
            final Set<String> principalsStr = new HashSet<String>();
            for (Iterator i = principals.iterator(); i.hasNext();) {
                final Principal p = (Principal) i.next();
                principalsStr.add(p.getName());
            }
            throw new SecurityException(
                    "Access denied! No entries found in the access file [" + accessFile + "] for any of the authenticated identities " + principalsStr);
        }
        private final Map<String, Object> environment;
        private final Properties properties;
        private final String accessFile;
    }

    /**
     * Authenticates JMX credentials (a String[] {user, password}).
     *
     * <p>Rocky Linux 9 / JDK 21 port: replaces the JDK-internal
     * com.sun.jmx.remote.security.JMXPluggableAuthenticator with the same
     * logic on public APIs: a JAAS LoginContext for
     * "jmx.remote.x.login.config", otherwise a comparison with the
     * user=password entries of "jmx.remote.x.password.file".</p>
     */
    static Subject authenticateCredentials(Map<String, Object> env, Object credentials) {
        if (!(credentials instanceof String[])) {
            throw new SecurityException("Credentials required");
        }
        final String[] aCredentials = (String[]) credentials;
        if (aCredentials.length != 2 || aCredentials[0] == null) {
            throw new SecurityException("Credentials should be String[] {username, password}");
        }
        final String username = aCredentials[0];
        final char[] password = aCredentials[1] == null ? new char[0] : aCredentials[1].toCharArray();

        final String loginConfig = (String) env.get("jmx.remote.x.login.config");
        if (loginConfig != null) {
            CallbackHandler handler = new CallbackHandler() {
                public void handle(Callback[] callbacks) throws UnsupportedCallbackException {
                    for (Callback cb : callbacks) {
                        if (cb instanceof NameCallback) {
                            ((NameCallback) cb).setName(username);
                        } else if (cb instanceof PasswordCallback) {
                            ((PasswordCallback) cb).setPassword(password);
                        } else {
                            throw new UnsupportedCallbackException(cb);
                        }
                    }
                }
            };
            try {
                LoginContext lc = new LoginContext(loginConfig, handler);
                lc.login();
                return lc.getSubject();
            } catch (LoginException ex) {
                SecurityException se = new SecurityException("Authentication failed! " + ex.getMessage());
                se.initCause(ex);
                throw se;
            }
        }

        final String passwordFile = (String) env.get("jmx.remote.x.password.file");
        if (passwordFile != null) {
            final Properties users;
            try {
                users = propertiesFromFile(passwordFile);
            } catch (IOException ex) {
                SecurityException se = new SecurityException("Authentication failed! Can not read " + passwordFile);
                se.initCause(ex);
                throw se;
            }
            final String expected = users.getProperty(username);
            if (expected != null && expected.equals(new String(password))) {
                Subject subject = new Subject();
                subject.getPrincipals().add(new JMXPrincipal(username));
                subject.setReadOnly();
                return subject;
            }
        }
        throw new SecurityException("Authentication failed! Invalid username or password");
    }

    /**
     * Loads the management properties: the file named by the
     * com.sun.grid.jgdi.management.config.file system property, overlaid by
     * the com.sun.grid.jgdi.management.* system properties.
     *
     * <p>Rocky Linux 9 / JDK 21 port: replaces the JDK-internal
     * sun.management.Agent.loadManagementProperties().</p>
     */
    private static Properties loadManagementProperties() {
        final Properties props = new Properties();
        final String configFile = System.getProperty(PropertyNames.CONFIG_FILE_NAME);
        if (configFile != null) {
            try {
                props.putAll(propertiesFromFile(configFile));
            } catch (FileNotFoundException ex) {
                throw new AgentConfigurationError(AGENT_EXCEPTION, ex, "config file not found: " + configFile);
            } catch (IOException ex) {
                throw new AgentConfigurationError(AGENT_EXCEPTION, ex, ex.getMessage());
            }
        }
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("com.sun.grid.jgdi.management.")) {
                props.setProperty(name, System.getProperty(name));
            }
        }
        return props.getProperty(PropertyNames.PORT) == null ? null : props;
    }

    private static Properties propertiesFromFile(String fname)
            throws IOException {
        Properties p = new Properties();
        if (fname == null) {
            return p;
        }
        FileInputStream fin = new FileInputStream(fname);
        p.load(fin);
        fin.close();
        return p;
    }

    /**
     * Initializes and starts the JMX Connector Server.
     * If the com.sun.management.jmxremote.port property is not defined,
     * simply return. Otherwise, attempts to load the config file, and
     * then calls {@link #initialize(java.lang.String, java.util.Properties)}.
     *
     **/
    public static synchronized JMXConnectorServer initialize() {

        // Load a new management properties
        final Properties props = loadManagementProperties();
        if (props == null) {
            return null;
        }

        final String portStr = props.getProperty(PropertyNames.PORT);

        // System.out.println("initializing: {port=" + portStr + ",
        //                     properties="+props+"}");
        return initialize(portStr, props);
    }

    /**
     * Initializes and starts a JMX Connector Server for remote
     * monitoring and management.
     **/
    public static synchronized JMXConnectorServer initialize(
            String portStr, Properties props) {

        // Get serverPort number
        final int serverPort;
        try {
            serverPort = Integer.parseInt(portStr);
        } catch (NumberFormatException x) {
            throw new AgentConfigurationError(INVALID_JMXREMOTE_PORT,
                    x, portStr);
        }
        if (serverPort < 0) {
            throw new AgentConfigurationError(INVALID_JMXREMOTE_PORT,
                    portStr);
        }

        // Do we use authentication?
        final String useAuthenticationStr = props.getProperty(
                PropertyNames.USE_AUTHENTICATION,
                DefaultValues.USE_AUTHENTICATION);
        final boolean useAuthentication = Boolean.valueOf(
                useAuthenticationStr).booleanValue();

        // Do we use SSL?
        final String useSslStr = props.getProperty(
                PropertyNames.USE_SSL, DefaultValues.USE_SSL);
        final boolean useSsl = Boolean.valueOf(useSslStr).booleanValue();

        // Do we use RMI Registry SSL?
        final String useRegistrySslStr = props.getProperty(
                PropertyNames.USE_REGISTRY_SSL,
                DefaultValues.USE_REGISTRY_SSL);
        final boolean useRegistrySsl = Boolean.valueOf(
                useRegistrySslStr).booleanValue();

        final String enabledCipherSuites = props.getProperty(PropertyNames.SSL_ENABLED_CIPHER_SUITES);
        String enabledCipherSuitesList[] = null;
        if (enabledCipherSuites != null) {
            StringTokenizer st = new StringTokenizer(
                    enabledCipherSuites, ",");
            int tokens = st.countTokens();
            enabledCipherSuitesList = new String[tokens];
            for (int i = 0; i < tokens; i++) {
                enabledCipherSuitesList[i] = st.nextToken();
            }
        }

        final String enabledProtocols = props.getProperty(PropertyNames.SSL_ENABLED_PROTOCOLS);
        String enabledProtocolsList[] = null;
        if (enabledProtocols != null) {
            StringTokenizer st = new StringTokenizer(enabledProtocols,
                    ",");
            int tokens = st.countTokens();
            enabledProtocolsList = new String[tokens];
            for (int i = 0; i < tokens; i++) {
                enabledProtocolsList[i] = st.nextToken();
            }
        }

        final String sslNeedClientAuthStr = props.getProperty(
                PropertyNames.SSL_NEED_CLIENT_AUTH,
                DefaultValues.SSL_NEED_CLIENT_AUTH);
        final boolean sslNeedClientAuth = Boolean.valueOf(
                sslNeedClientAuthStr).booleanValue();
        String serverKeystorePassword = null;
        String loginConfigName = null;
        String passwordFileName = null;
        String keystorePasswordFileName = null;
        String accessFileName = null;

        // Initialize settings when authentication is active
        if (useAuthentication) {

            // Get non-default login configuration
            loginConfigName = props.getProperty(PropertyNames.LOGIN_CONFIG_NAME);

            if (loginConfigName == null) {
                // Get password file
                passwordFileName = props.getProperty(
                        PropertyNames.PASSWORD_FILE_NAME,
                        getDefaultFileName(DefaultValues.PASSWORD_FILE_NAME));
                checkPasswordFile(passwordFileName);
            }

            // Get access file
            accessFileName = props.getProperty(
                    PropertyNames.ACCESS_FILE_NAME,
                    getDefaultFileName(DefaultValues.ACCESS_FILE_NAME));
            checkAccessFile(accessFileName);
        }

        if (useSsl) {

            // Get keystore password file
            keystorePasswordFileName = props.getProperty(PropertyNames.SSL_SERVER_KEYSTORE_PASSWORD_FILE);

            // get the keystore password from the keystore password file
            // (/var/sgeCA/portNNNN/sge_cell/private/keystore.password)
            // workaround for euid problem of libjvm under Linux otherwise jmxremote.password
            // could have been used
            try {
                serverKeystorePassword = propertiesFromFile(keystorePasswordFileName).getProperty(PropertyNames.SSL_SERVER_KEYSTORE_PASSWORD);
            } catch (IOException ex) {
                throw new AgentConfigurationError(AGENT_EXCEPTION, ex, ex.getMessage());
            }

            // setup SSLContext to use different TrustManager and KeyManager
            final String serverKeystore = props.getProperty(PropertyNames.SSL_SERVER_KEYSTORE);

            File serverKeystoreFile = new File(serverKeystore);
            File caTop = JGDIAgent.getCaTop();
            String serverHost = "";
            try {
                serverHost = InetAddress.getLocalHost().getHostName();
            } catch (UnknownHostException ex) {
                throw new AgentConfigurationError(AGENT_EXCEPTION, ex, "Can't resolve local host");
            }
            char[] pw = (serverKeystorePassword != null) ? serverKeystorePassword.toCharArray() : "".toCharArray();
            log.log(Level.FINE, "SSLHelper.init: caTop = {0} serverKeystore = {1} serverKeystorePW = {2}",
                    new Object[]{caTop, serverKeystore, (serverKeystorePassword != null) ? serverKeystorePassword : "-empty pw-"});
            SSLHelper.getInstanceByKey(serverHost, serverPort, caTop).setKeystore(serverKeystoreFile, pw);
        }

        if (log.isLoggable(Level.FINE)) {
            log.log(Level.FINE,
                    "initialize",
                    "Starting JMX Connector Server:" + "\n\t" + PropertyNames.PORT + "=" + serverPort + "\n\t" + PropertyNames.USE_SSL + "=" + useSsl + "\n\t" + PropertyNames.USE_REGISTRY_SSL + "=" + useRegistrySsl + "\n\t" + PropertyNames.SSL_ENABLED_CIPHER_SUITES + "=" + enabledCipherSuites + "\n\t" + PropertyNames.SSL_ENABLED_PROTOCOLS + "=" + enabledProtocols + "\n\t" + PropertyNames.SSL_NEED_CLIENT_AUTH + "=" + sslNeedClientAuth + "\n\t" + PropertyNames.USE_AUTHENTICATION + "=" + useAuthentication + (useAuthentication ? (loginConfigName == null ? ("\n\t" + PropertyNames.PASSWORD_FILE_NAME + "=" + passwordFileName)
                    : ("\n\t" + PropertyNames.LOGIN_CONFIG_NAME + "=" + loginConfigName))
                    : "\n\t" + "No Authentication") + (useAuthentication ? ("\n\t" + PropertyNames.ACCESS_FILE_NAME + "=" + accessFileName)
                    : "") + "");
        }

        final MBeanServer mbs = ManagementFactory.getPlatformMBeanServer();
        JMXConnectorServer cs = null;
        try {
            cs = exportMBeanServer(mbs, serverPort, useSsl, useRegistrySsl,
                    enabledCipherSuitesList, enabledProtocolsList,
                    sslNeedClientAuth, useAuthentication,
                    loginConfigName, passwordFileName, accessFileName);

            final JMXServiceURL url = cs.getAddress();
            if (log.isLoggable(Level.FINE)) {
                log.log(Level.FINE, "initialize", "JMX Connector ready at: " +
                        new JMXServiceURL(url.getProtocol(), url.getHost(),
                        url.getPort(), "/jndi/rmi://" + url.getHost() + ":" + serverPort + "/" + "jmxrmi").toString());
            }
        } catch (Exception e) {
            throw new AgentConfigurationError(AGENT_EXCEPTION, e, e.toString());
        }
        return cs;
    }

    /*
     * Creates and starts a RMI Connector Server for "local" monitoring 
     * and management. 
     */
    public static JMXConnectorServer startLocalConnectorServer() {
        // Ensure cryptographically strong random number generater used
        // to choose the object number - see java.rmi.server.ObjID
        System.setProperty("java.rmi.server.randomIDs", "true");

        Map<String, Object> env = new HashMap<String, Object>();

        // The local connector server need only be available via the
        // loopback connection. 
        String localhost = "localhost";
        InetAddress lh = null;
        try {
            lh = InetAddress.getByName(localhost);
            localhost = lh.getHostAddress();
        } catch (UnknownHostException x) {
        }

        // localhost unknown or (somehow) didn't resolve to
        // a loopback address.
        if (lh == null || !lh.isLoopbackAddress()) {
            localhost = "127.0.0.1";
        }

        MBeanServer mbs = ManagementFactory.getPlatformMBeanServer();
        try {
            JMXServiceURL url = new JMXServiceURL("rmi", localhost, 0);
            JMXConnectorServer server = JMXConnectorServerFactory.newJMXConnectorServer(url, env, mbs);
            server.start();
            return server;
        } catch (Exception e) {
            throw new AgentConfigurationError(AGENT_EXCEPTION, e, e.toString());
        }
    }

    private static void checkPasswordFile(String passwordFileName) {
        if (passwordFileName == null || passwordFileName.length() == 0) {
            throw new AgentConfigurationError(PASSWORD_FILE_NOT_SET);
        }
        File file = new File(passwordFileName);
        if (!file.exists()) {
            throw new AgentConfigurationError(PASSWORD_FILE_NOT_FOUND,
                    passwordFileName);
        }

        if (!file.canRead()) {
            throw new AgentConfigurationError(
                    PASSWORD_FILE_NOT_READABLE, passwordFileName);
        }

        // Rocky Linux 9 / JDK 21 port: sun.management.FileSystem ->
        // java.nio.file POSIX permissions (owner-only access required)
        try {
            final Path path = file.toPath();
            final PosixFileAttributeView view =
                    Files.getFileAttributeView(path, PosixFileAttributeView.class);
            if (view != null) {
                boolean userOnly = true;
                for (PosixFilePermission perm : view.readAttributes().permissions()) {
                    if (perm != PosixFilePermission.OWNER_READ
                            && perm != PosixFilePermission.OWNER_WRITE
                            && perm != PosixFilePermission.OWNER_EXECUTE) {
                        userOnly = false;
                    }
                }
                if (!userOnly) {
                    final String msg = "Password file read access must be restricted: " + passwordFileName;
                    log.log(Level.FINE, "initialize", msg);
                    throw new AgentConfigurationError(
                            PASSWORD_FILE_ACCESS_NOT_RESTRICTED,
                            passwordFileName);
                }
            }
        } catch (IOException e) {
            throw new AgentConfigurationError(
                    PASSWORD_FILE_READ_FAILED, e, passwordFileName);
        }
    }

    private static void checkAccessFile(String accessFileName) {
        if (accessFileName == null || accessFileName.length() == 0) {
            throw new AgentConfigurationError(ACCESS_FILE_NOT_SET);
        }
        File file = new File(accessFileName);
        if (!file.exists()) {
            throw new AgentConfigurationError(ACCESS_FILE_NOT_FOUND,
                    accessFileName);
        }

        if (!file.canRead()) {
            throw new AgentConfigurationError(ACCESS_FILE_NOT_READABLE,
                    accessFileName);
        }
    }

    /**
     * Compute the full path name for a default file.
     * @param basename basename (with extension) of the default file.
     * @return ${JRE}/lib/management/${basename}
     **/
    private static String getDefaultFileName(String basename) {
        final String fileSeparator = File.separator;
        return System.getProperty("java.home") + fileSeparator + "lib" + fileSeparator + "management" + fileSeparator + basename;
    }

    private static JMXConnectorServer exportMBeanServer(
            MBeanServer mbs, int serverPort, boolean useSsl,
            boolean useRegistrySsl, String[] enabledCipherSuites,
            String[] enabledProtocols, boolean sslNeedClientAuth,
            boolean useAuthentication, String loginConfigName,
            String passwordFileName, String accessFileName)
            throws IOException, MalformedURLException {

        /* Make sure we use non-guessable RMI object IDs.  Otherwise
         * attackers could hijack open connections by guessing their
         * IDs.  */
        System.setProperty("java.rmi.server.randomIDs", "true");

        JMXServiceURL url = new JMXServiceURL("rmi", null, 0);

        Map<String, Object> env = new HashMap<String, Object>();
        if (useAuthentication) {
            if (loginConfigName != null) {
                env.put("jmx.remote.x.login.config", loginConfigName);
            }
            if (passwordFileName != null) {
                env.put("jmx.remote.x.password.file", passwordFileName);
            }

            env.put("jmx.remote.x.access.file", accessFileName);

            if (env.get("jmx.remote.x.password.file") != null || env.get("jmx.remote.x.login.config") != null) {
                env.put(JMXConnectorServer.AUTHENTICATOR,
                        new AccessFileCheckerAuthenticator(env));
            }
        }

        RMIClientSocketFactory csf = null;
        RMIServerSocketFactory ssf = null;

        if (useSsl || useRegistrySsl) {
            csf = new JGDISslRMIClientSocketFactory(url.getHost(), serverPort, JGDIAgent.getCaTop());
            ssf = new JGDISslRMIServerSocketFactory(url.getHost(), serverPort, JGDIAgent.getCaTop(), enabledCipherSuites,
                    enabledProtocols, sslNeedClientAuth);
        }

        if (useSsl) {
            env.put(
                    RMIConnectorServer.RMI_CLIENT_SOCKET_FACTORY_ATTRIBUTE,
                    csf);
            env.put(
                    RMIConnectorServer.RMI_SERVER_SOCKET_FACTORY_ATTRIBUTE,
                    ssf);
        }

        JMXConnectorServer connServer = null;
        try {
            // explicit RMI server object, so it can be published in our
            // own registry below (replaces exporter.firstExported)
            rmiServer = new RMIJRMPServerImpl(0,
                    useSsl ? csf : null, useSsl ? ssf : null, env);
            connServer = new RMIConnectorServer(url, env, rmiServer, mbs);
            connServer.start();
        } catch (IOException e) {
            if (connServer == null) {
                throw new AgentConfigurationError(
                        CONNECTOR_SERVER_IO_ERROR, e, url.toString());
            } else {
                throw new AgentConfigurationError(
                        CONNECTOR_SERVER_IO_ERROR, e, connServer.getAddress().toString());
            }
        }

        if (useRegistrySsl) {
            if (registry == null) {
                try {
                    registry = LocateRegistry.createRegistry(serverPort, csf, ssf);
                    registry.bind("jmxrmi", rmiServer.toStub());
                } catch (RemoteException ex) {
                   throw new AgentConfigurationError(
                           CONNECTOR_SERVER_IO_ERROR, ex, ex.getMessage());
                } catch (AlreadyBoundException ex) {
                   throw new AgentConfigurationError(
                           CONNECTOR_SERVER_IO_ERROR, ex, ex.getMessage());
                }
            } else {
                registry.rebind("jmxrmi", rmiServer.toStub());
            }
        } else {
            if (registry == null) {
                try {
                    registry = LocateRegistry.createRegistry(serverPort);
                    registry.bind("jmxrmi", rmiServer.toStub());
                } catch (RemoteException ex) {
                   throw new AgentConfigurationError(
                           CONNECTOR_SERVER_IO_ERROR, ex, ex.getMessage());
                } catch (AlreadyBoundException ex) {
                   throw new AgentConfigurationError(
                           CONNECTOR_SERVER_IO_ERROR, ex, ex.getMessage());
                }
            } else {
                registry.rebind("jmxrmi", rmiServer.toStub());
            }
        }

        /* (Original note, kept for reference - the port now uses the
        explicit RMIServerImpl variant described here.)
        Our exporter remembers the first object it was asked to
        export, which will be an RMIServerImpl appropriate for
        publication in our special registry.  We could
        alternatively have constructed the RMIServerImpl explicitly
        and then constructed an RMIConnectorServer passing it as a
        parameter, but that's quite a bit more verbose and pulls in
        lots of knowledge of the RMI connector.  */

        return connServer;
    }

    public static void resetRegistry() {
        try {
            if (rmiServer != null) {
                try {
                    rmiServer.close();
                } catch (RemoteException ex) {
                    throw ex;
                } catch (IOException ex) {
                    throw new AgentConfigurationError(CONNECTOR_SERVER_IO_ERROR, ex, ex.getMessage());
                }
                rmiServer = null;
            }
            ConnectorBootstrap.registry.unbind("jmxrmi");
        } catch (RemoteException ex) {
            throw new AgentConfigurationError(
                           CONNECTOR_SERVER_IO_ERROR, ex, ex.getMessage());
        } catch (NotBoundException ex) {
            throw new AgentConfigurationError(
                           CONNECTOR_SERVER_IO_ERROR, ex, ex.getMessage());
        }
    }

    /**
     * This class cannot be instantiated.
     **/
    private ConnectorBootstrap() {
    }
}
