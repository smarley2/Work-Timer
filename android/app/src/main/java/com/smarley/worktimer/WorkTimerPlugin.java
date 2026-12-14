package com.smarley.worktimer;

import android.Manifest;
import android.app.AlarmManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import com.getcapacitor.JSArray;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.google.android.gms.location.LocationServices;

@CapacitorPlugin(name="WorkTimer")
public class WorkTimerPlugin extends Plugin {
    @PluginMethod public void getState(PluginCall call){try{call.resolve(JSObject.fromJSONObject(WorkTimerState.get(getContext()).snapshot()));}catch(Exception e){call.reject(e.getMessage());}}
    @PluginMethod public void startManual(PluginCall call){WorkTimerState.get(getContext()).start("manual");call.resolve();}
    @PluginMethod public void stopManual(PluginCall call){WorkTimerState.get(getContext()).stop(true);call.resolve();}
    @PluginMethod public void resetDay(PluginCall call){WorkTimerState.get(getContext()).resetToday();call.resolve();}
    @PluginMethod public void configure(PluginCall call){
        try{
            JSArray w=call.getArray("week");
            if(w==null||w.length()!=7){call.reject("Seven daily goals are required.");return;}
            int[] week=new int[7];for(int i=0;i<7;i++)week[i]=w.getInt(i);
            WorkTimerState.get(getContext()).configure(week,call.getInt("breakMinutes",0),Boolean.TRUE.equals(call.getBoolean("geoEnabled",false)),call.getDouble("latitude",0.0),call.getDouble("longitude",0.0),call.getFloat("radiusMeters",150f));
            call.resolve();
        }catch(Exception e){call.reject(e.getMessage());}
    }
    @PluginMethod public void getHistory(PluginCall call){try{call.resolve(JSObject.fromJSONObject(WorkTimerState.get(getContext()).history()));}catch(Exception e){call.reject(e.getMessage());}}
    @PluginMethod public void saveDay(PluginCall call){
        try{
            JSArray sessions=call.getArray("sessions");
            if(sessions==null){call.reject("Sessions are required.");return;}
            Long expected=call.getLong("checksum");if(expected==null){call.reject("Missing checksum.");return;}
            WorkTimerState.get(getContext()).saveDay(call.getString("day"),sessions,expected);call.resolve();
        }catch(Exception e){call.reject(e.getMessage());}
    }
    @PluginMethod public void addAdjustment(PluginCall call){try{WorkTimerState.get(getContext()).addAdjustment(call.getString("day"),call.getInt("minutes",0),call.getString("note",""));call.resolve();}catch(Exception e){call.reject(e.getMessage());}}
    @PluginMethod public void deleteAdjustment(PluginCall call){Long id=call.getLong("id");if(id==null){call.reject("Missing id.");return;}WorkTimerState.get(getContext()).deleteAdjustment(id);call.resolve();}
    @PluginMethod public void setBalance(PluginCall call){try{WorkTimerState.get(getContext()).setBalance(call.getInt("minutes",0));call.resolve();}catch(Exception e){call.reject(e.getMessage());}}
    @PluginMethod public void shareFile(PluginCall call){
        try{
            String name=call.getString("filename","work-timer.csv").replaceAll("[^A-Za-z0-9._-]","_");
            File file=new File(getContext().getCacheDir(),name);
            try(FileOutputStream out=new FileOutputStream(file)){out.write(call.getString("content","").getBytes(StandardCharsets.UTF_8));}
            Uri uri=FileProvider.getUriForFile(getContext(),getContext().getPackageName()+".fileprovider",file);
            Intent send=new Intent(Intent.ACTION_SEND).setType(call.getString("mimeType","text/csv")).putExtra(Intent.EXTRA_STREAM,uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            getActivity().startActivity(Intent.createChooser(send,"Export work log"));
            call.resolve();
        }catch(Exception e){call.reject(e.getMessage());}
    }
    /** Asks for what is still missing, one step per tap. Location steps only when {location:true}. */
    @PluginMethod public void requestPermissions(PluginCall call){
        boolean location=Boolean.TRUE.equals(call.getBoolean("location",true));
        java.util.ArrayList<String> needed=new java.util.ArrayList<>();
        if(location&&ContextCompat.checkSelfPermission(getContext(),Manifest.permission.ACCESS_COARSE_LOCATION)!=PackageManager.PERMISSION_GRANTED)needed.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if(location&&ContextCompat.checkSelfPermission(getContext(),Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)needed.add(Manifest.permission.ACCESS_FINE_LOCATION);
        if(Build.VERSION.SDK_INT>=33&&ContextCompat.checkSelfPermission(getContext(),Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)needed.add(Manifest.permission.POST_NOTIFICATIONS);
        if(!needed.isEmpty()){
            ActivityCompat.requestPermissions(getActivity(),needed.toArray(new String[0]),909);
            JSObject result=new JSObject();
            result.put("next",(needed.contains(Manifest.permission.ACCESS_FINE_LOCATION)?"Select precise location.":"Allow notifications.")+" Then tap again for the next step.");
            call.resolve(result);return;
        }
        if(location&&Build.VERSION.SDK_INT>=29&&!GeofenceController.hasBackgroundPermission(getContext())){
            getActivity().startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getContext().getPackageName())));
            JSObject result=new JSObject();result.put("next","Choose Location > Allow all the time.");call.resolve(result);return;
        }
        // Optional: without it alarms still fire, only later. Asked last so declining it never blocks location.
        AlarmManager alarms=getContext().getSystemService(AlarmManager.class);
        if(Build.VERSION.SDK_INT>=31&&!alarms.canScheduleExactAlarms()){
            getActivity().startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,Uri.parse("package:"+getContext().getPackageName())));
            GeofenceController.sync(getContext());
            JSObject result=new JSObject();result.put("next","Optional: allow alarms and reminders for on-time alerts.");call.resolve(result);return;
        }
        GeofenceController.sync(getContext());
        WorkTimerState state=WorkTimerState.get(getContext());state.scheduleGoal();state.scheduleBreak();
        JSObject result=new JSObject();result.put("next","All permissions are set.");call.resolve(result);
    }
    @PluginMethod public void getCurrentLocation(PluginCall call){
        if(!GeofenceController.hasFinePermission(getContext())){call.reject("Allow precise location first.");return;}
        try{LocationServices.getFusedLocationProviderClient(getContext()).getCurrentLocation(com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY,null).addOnSuccessListener(location->{if(location==null)call.reject("Current location is unavailable.");else{JSObject result=new JSObject();result.put("latitude",location.getLatitude());result.put("longitude",location.getLongitude());call.resolve(result);}}).addOnFailureListener(e->call.reject(e.getMessage()));}catch(SecurityException e){call.reject("Location permission was not granted.");}
    }
}
