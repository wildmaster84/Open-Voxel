package net.openvoxel.engine.world;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.LongFunction;

/** Single-writer-serialized map, with atomic immutable entries for the
 * lock-free lighting and mesh readers. Reclaim tombstones before growing. */
public final class ChunkMap {
    private static final class Entry {
        final long key;
        final Chunk chunk;
        Entry(long key,Chunk chunk){this.key=key;this.chunk=chunk;}
    }
    private static final Entry TOMBSTONE=new Entry(0,null);
    private static final class Table {
        final AtomicReferenceArray<Entry> entries;
        final int mask;
        Table(int capacity){entries=new AtomicReferenceArray<>(capacity);mask=capacity-1;}
    }
    private volatile Table table=new Table(1024);
    private volatile int size;
    private int used;

    public int size(){return size;}
    public Chunk get(long key){
        Table t=table;
        for(int i=ChunkKey.hash(key)&t.mask;;i=(i+1)&t.mask){
            Entry e=t.entries.get(i);
            if(e==null)return null;
            if(e!=TOMBSTONE&&e.key==key)return e.chunk;
        }
    }
    public synchronized Chunk putIfAbsent(long key,Chunk c){
        if(c==null)throw new NullPointerException("chunk");
        Table t=table;
        int i=slot(t,key);
        Entry e=t.entries.get(i);
        if(e!=null&&e!=TOMBSTONE)return e.chunk;
        insert(t,i,key,c);
        return null;
    }
    public synchronized Chunk computeIfAbsent(long key,LongFunction<Chunk> fn){
        Table t=table;
        int i=slot(t,key);
        Entry e=t.entries.get(i);
        if(e!=null&&e!=TOMBSTONE)return e.chunk;
        Chunk c=fn.apply(key);
        if(c!=null)insert(t,i,key,c);
        return c;
    }
    public synchronized Chunk remove(long key){
        Table t=table;
        int i=slot(t,key);
        Entry e=t.entries.get(i);
        if(e==null||e==TOMBSTONE)return null;
        t.entries.set(i,TOMBSTONE);size--;
        if(used>=size*4&&used>64)rehash(Math.max(1024,Integer.highestOneBit(Math.max(1,size*4-1))<<1));
        return e.chunk;
    }
    public synchronized ArrayList<Chunk> snapshot(){
        Table t=table;
        ArrayList<Chunk> out=new ArrayList<>(size);
        for(int i=0;i<t.entries.length();i++){
            Entry e=t.entries.get(i);
            if(e!=null&&e!=TOMBSTONE)out.add(e.chunk);
        }
        return out;
    }
    private static int slot(Table t,long key){
        int first=-1;
        for(int i=ChunkKey.hash(key)&t.mask;;i=(i+1)&t.mask){
            Entry e=t.entries.get(i);
            if(e==null)return first>=0?first:i;
            if(e==TOMBSTONE){if(first<0)first=i;}
            else if(e.key==key)return i;
        }
    }
    private void insert(Table t,int i,long key,Chunk c){
        if(t.entries.get(i)==null)used++;
        t.entries.set(i,new Entry(key,c));size++;
        int capacity=t.entries.length();
        if(used>=capacity*3/4)rehash(size>=capacity/2?capacity*2:capacity);
    }
    private void rehash(int capacity){
        Table old=table,next=new Table(capacity);
        for(int i=0;i<old.entries.length();i++){
            Entry e=old.entries.get(i);
            if(e==null||e==TOMBSTONE)continue;
            int j=slot(next,e.key);
            next.entries.set(j,e);
        }
        used=size;table=next;
    }
}
