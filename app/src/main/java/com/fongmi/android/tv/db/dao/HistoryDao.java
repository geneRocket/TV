package com.fongmi.android.tv.db.dao;

import androidx.room.Dao;
import androidx.room.Query;

import com.fongmi.android.tv.bean.History;

import java.util.List;

@Dao
public abstract class HistoryDao extends BaseDao<History> {

    @Query("SELECT * FROM History WHERE cid = :cid ORDER BY createTime DESC")
    public abstract List<History> find(int cid);

    @Query("SELECT * FROM History WHERE cid IN (:cids) ORDER BY createTime DESC")
    public abstract List<History> find(List<Integer> cids);

    @Query("SELECT * FROM History WHERE cid = :cid AND `key` = :key")
    public abstract History find(int cid, String key);

    @Query("SELECT * FROM History WHERE cid = :cid AND vodName = :vodName")
    public abstract List<History> findByName(int cid, String vodName);

    @Query("SELECT * FROM History WHERE cid IN (:cids) AND vodName = :vodName")
    public abstract List<History> findByName(List<Integer> cids, String vodName);

    @Query("UPDATE History SET vodPic = :picture WHERE cid = :cid AND `key` = :key AND createTime = :time AND vodPic IS :previous")
    public abstract int updatePoster(int cid, String key, long time, String previous, String picture);

    @Query("DELETE FROM History WHERE cid = :cid AND `key` = :key")
    public abstract void delete(int cid, String key);

    @Query("DELETE FROM History WHERE cid = :cid")
    public abstract void delete(int cid);

    @Query("DELETE FROM History WHERE cid IN (:cids)")
    public abstract void delete(List<Integer> cids);

    @Query("DELETE FROM History")
    public abstract void delete();
}
