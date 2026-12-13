package com.follarce.package_manager;

import com.follarce.domain.auth.Capability;
import com.follarce.domain.auth.UserAccount;
import com.follarce.domain.packageinfo.PackageIndex;
import com.follarce.domain.packageinfo.PackageInstallation;
import com.follarce.domain.packageinfo.PackageRelease;
import com.follarce.domain.port.Isolation;
import com.follarce.domain.vfs.BinaryContent;
import com.follarce.domain.vfs.ObjectHash;
import com.follarce.domain.vfs.StoredObject;
import com.follarce.persistence.postgres.transaction.JdbcTransactionExecutor;
import com.follarce.persistence.sqlite.PackageDescriptor;
import com.follarce.persistence.sqlite.SqlitePackageReader;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Installs the bundled applications once per user from shared immutable package bytes. */
public final class BundledPackageService {
    private static final List<Bundled> PACKAGES = load();
    private final JdbcTransactionExecutor transactions;
    private final Clock clock;

    public BundledPackageService(JdbcTransactionExecutor transactions, Clock clock) {
        this.transactions = java.util.Objects.requireNonNull(transactions);
        this.clock = java.util.Objects.requireNonNull(clock);
    }

    public void ensureAllUsers() {
        List<UserAccount> users = transactions.inTransaction(Isolation.READ_COMMITTED,
                transaction -> transaction.auth().findUsers());
        for (UserAccount user : users) {
            if (user.status() == UserAccount.Status.ACTIVE) ensureUser(user.userId());
        }
    }

    public void ensureUser(UUID userId) {
        transactions.inUserTransaction(userId, Isolation.SERIALIZABLE, transaction -> {
            Set<Capability> current = transaction.auth().capabilities(userId);
            if (!current.contains(Capability.PACKAGE_IMPORT)
                    || !current.contains(Capability.PACKAGE_BIND)) {
                Set<Capability> grants = new LinkedHashSet<>(current);
                grants.add(Capability.PACKAGE_IMPORT);
                grants.add(Capability.PACKAGE_BIND);
                transaction.auth().replaceCapabilities(userId, Set.copyOf(grants));
            }
            for (Bundled bundled : PACKAGES) {
                PackageDescriptor descriptor = bundled.descriptor();
                ObjectHash fileHash = new ObjectHash(descriptor.databaseFileHash());
                if (transaction.packages().findInstalledReleaseByDatabaseFileHash(userId,
                        fileHash).isPresent()) continue;
                byte[] bytes = bundled.bytes();
                PackageCapabilityPolicy.inspect(bytes, descriptor).requireUserCapabilities(
                        transaction.auth().capabilities(userId));
                StoredObject object = StoredObject.create(new BinaryContent(bytes),
                        "application/vnd.sqlite3", clock.instant());
                if (!object.objectHash().equals(fileHash)) {
                    throw new IllegalStateException("Bundled package file hash changed");
                }
                transaction.vfs().saveObject(object);
                PackageRelease release = new PackageRelease(new PackageRelease.Coordinate(
                        descriptor.namespace(), descriptor.name(), descriptor.version()),
                        new PackageRelease.Hash(new ObjectHash(descriptor.packageHash())),
                        fileHash, fileHash, clock.instant());
                PackageIndex index = new PackageIndex(release, descriptor.moduleIndex(),
                        descriptor.dependencyIndex(), descriptor.entrypoints(),
                        descriptor.exports(), descriptor.capabilityIndex());
                if (!index.dependencies().isEmpty()) {
                    throw new IllegalStateException("Bundled package dependencies are unsupported");
                }
                if (transaction.packages().registerRelease(index)
                        == com.follarce.domain.port.PackageRepository.ReleaseWriteResult.COORDINATE_CONFLICT) {
                    throw new IllegalStateException("Bundled package coordinate conflicts: "
                            + release.coordinate().key());
                }
                transaction.packages().publishInstallation(UUID.randomUUID(), userId,
                        fileHash, "LOCAL", List.of(new PackageInstallation.Member(
                                release.coordinate(), release.packageHash().value(), fileHash,
                                0, false)), clock.instant());
            }
            return null;
        });
    }

    private static List<Bundled> load() {
        List<Bundled> packages = new ArrayList<>();
        for (String name : List.of("snake", "editor", "freedoom")) {
            String resource = "/bundled-packages/" + name + ".db";
            try (var input = BundledPackageService.class.getResourceAsStream(resource)) {
                if (input == null) throw new IllegalStateException("Missing " + resource);
                byte[] bytes = input.readAllBytes();
                packages.add(new Bundled(bytes, new SqlitePackageReader().inspect(bytes)));
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot load " + resource, failure);
            }
        }
        return List.copyOf(packages);
    }

    private record Bundled(byte[] bytes, PackageDescriptor descriptor) { }
}
