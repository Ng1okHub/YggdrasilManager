package ng1ok.yggdrasilmanager.root;

import android.os.ParcelFileDescriptor;

/** Runs CA trust operations inside the libsu root process and streams UTF-8 results. */
interface IRootCaTrustService {
    /**
     * Lists readable and invalid user-installed CAs.
     * The pipe starts with `EXIT\t<status>` and continues with manager protocol lines.
     * @param userId Android user whose CA store is read.
     * @return Pipe containing the exit status and certificate inventory.
     */
    ParcelFileDescriptor certificates(int userId);

    /**
     * Reads live CA aliases for the requested UIDs.
     * The pipe starts with `EXIT\t<status>` and continues with manager protocol lines.
     * @param uids Distinct Android UIDs to query.
     * @return Pipe containing the exit status and rule snapshot.
     */
    ParcelFileDescriptor rules(in int[] uids);

    /**
     * Replaces a UID's aliases with its user's installed CAs.
     * The pipe starts with `EXIT\t<status>` followed by any diagnostic output.
     * @param uid Android UID whose aliases are replaced.
     * @param repairPermissions Whether to repair CA store permissions and SELinux labels.
     * @return Pipe containing the exit status and diagnostic output.
     */
    ParcelFileDescriptor sync(int uid, boolean repairPermissions);

    /**
     * Removes a UID's CA aliases and managed copies.
     * The pipe starts with `EXIT\t<status>` followed by any diagnostic output.
     * @param uid Android UID whose aliases are removed.
     * @return Pipe containing the exit status and diagnostic output.
     */
    ParcelFileDescriptor clear(int uid);
}
