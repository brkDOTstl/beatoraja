-- F12 skin settings. 1280x720 design coordinates from the top left.
-- The engine owns preview time, option data, skin history and the selected play side.
local header = {
    type = 9, name = "Enhanced / Skin Studio", w = 1280, h = 720,
    scene = 3000, input = 500, fadeout = 500, property = {}, filepath = {}
}

local function main()
    local state = require("main_state")
    local s = {}
    for k,v in pairs(header) do s[k] = v end
    s.source = {{id = "ui", path = "studio.png"}}
    s.font = {{id = 0, path = "../../../font/VL-Gothic-Regular.ttf"}}
    s.image, s.imageset, s.text, s.destination = {}, {}, {}, {}
    s.skinpreview = {id = "preview"}
    s.skinSelect = {defaultCategory = 0, customOffsetStyle = 0, customPropertyCount = 10, customBMS = {}}
    local bg, surface, field, line = {11,12,14}, {18,20,23}, {27,30,34}, {46,49,55}
    local ink, light, muted, accent = {245,246,248}, {198,204,212}, {148,157,170}, {106,238,202}
    local white = {255,255,255}

    local visibleIf
    local function place(id,x,y,w,h,color,show,hover)
        local d = {id=id, dst={{x=x, y=720-y-h, w=w, h=h,
            r=color[1], g=color[2], b=color[3], a=color[4] or 255}}}
        d.draw=show or visibleIf
        if hover then d.mouseRect={x=0,y=0,w=w,h=h} end
        table.insert(s.destination,d)
    end
    local function tile(id,n,action,click)
        local flat = n==0 or n==10 or n==11
        table.insert(s.image,{id=id,src="ui",x=n*32+(flat and 8 or 0),y=flat and 8 or 0,
            w=flat and 16 or 32,h=flat and 16 or 32,act=action,click=click or 0})
    end
    local icons={"left","right","restart","toggle","back","forward","layers","brand","tune","off","on","mouse"}
    tile("fill",0)
    for i,name in ipairs(icons) do tile(name,i) end
    local function rect(x,y,w,h,c,show) place("fill",x,y,w,h,c,show) end
    local function icon(id,x,y,size,c,show) place(id,x,y,size,size,c,show) end
    local function text(id,label,x,y,w,size,c,align,show)
        local spec={id=id,font=0,size=size,align=align or 0,overflow=1}
        if type(label)=="number" then spec.ref=label else spec.constantText=label end
        table.insert(s.text,spec)
        place(id,x,y,w,size,c,show)
    end
    local function hit(id,event,click,x,y,w,h,c,show)
        tile(id,0,event,click)
        place(id,x,y,w,h,c,show)
    end
    local function hover(x,y,w,h,show)
        place("fill",x,y,w,h,{160,220,215,27},show,true)
    end
    local function present(ref)
        local value=state.text(ref)
        return value~=nil and value~=""
    end

    rect(0,0,1280,720,bg)
    rect(0,0,1280,58,surface)
    rect(0,57,1280,1,line)
    icon("brand",22,15,28,accent)
    text("title","皮膚設定",62,18,142,22,ink)
    rect(169,19,1,20,line)
    text("sub","SKIN STUDIO",187,22,200,15,muted)
    text("side","F5   1P / 2P（獨立設定）",1048,22,300,14,light,2)
    rect(1072,18,1,22,line)
    rect(1096,16,48,26,field)
    text("esc","ESC",1120,22,42,14,ink,1)
    text("exit","保存並返回",1256,21,102,16,ink,2)

    -- A non-interactive demo with its own pause target, separate from change_skin.
    local function empty() return not present(50) or state.event_index(179)==1 end
    rect(23,77,770,434,line)
    rect(24,78,768,432,{5,6,8})
    text("empty","無可用預覽",408,282,640,20,muted,1,empty)
    place("preview",24,78,768,432,white)
    visibleIf = function() return not empty() end
    rect(24,510,768,48,surface)
    hit("preview-click",192,0,24,78,768,432,{0,0,0,0})
    local function control(id,action,x,w,symbol,caption)
        hit("action-"..id,action,0,x,513,w,42,surface)
        hover(x,513,w,42)
        icon(symbol,x+12,523,22,accent)
        text("control-"..id,caption,x+41,527,w-48,15,light)
    end
    control("restart",191,28,134,"restart","重新播放")
    control("pause",192,162,158,"toggle","播放 / 暫停")
    rect(325,523,1,22,line)
    hit("seek",193,2,336,513,214,42,surface)
    hover(336,513,107,42)
    hover(443,513,107,42)
    icon("back",350,523,22,light)
    text("minus","-5 s",383,527,48,16,ink)
    text("plus","+5 s",463,527,48,16,ink)
    icon("forward",514,523,22,light)
    rect(560,523,1,22,line)
    hit("scenario",194,2,572,513,216,42,surface)
    hover(572,513,108,42)
    hover(680,513,108,42)
    icon("left",582,524,20,muted)
    icon("layers",626,524,20,accent)
    text("scene","場景",654,526,86,16,ink)
    icon("right",758,524,20,muted)

    visibleIf=nil

    -- Type IDs 0..15 and 16..18 occupy different native event ranges.
    local function group(name,y,items)
        text("group-"..name,name,24,y+9,74,14,muted)
        local step=688/#items
        for i,it in ipairs(items) do
            local t=it[1]
            local event=t<16 and 170+t or 386+t-16
            local key="type-"..t
            local x,w=104+(i-1)*step,step-4
            table.insert(s.imageset,{id=key,images={"off","on"},act=event,ref=event})
            place(key,x,y,w,33,white)
            hover(x,y,w,33)
            rect(x,y+31,w,2,accent,function() return state.event_index(event)==1 end)
            text(key.."-label",it[2],x+w/2,y+9,w-6,15,ink,1)
        end
    end
    group("PLAY",578,{{0,"7 KEY"},{1,"5 KEY"},{2,"14 KEY"},{3,"10 KEY"},{4,"9 KEY"},{16,"24 KEY"},{17,"24 DOUBLE"}})
    group("BATTLE",619,{{12,"7 KEY"},{13,"5 KEY"},{14,"9 KEY"},{18,"24 KEY"}})
    group("SCREEN",660,{{5,"選曲"},{6,"決定"},{7,"結果"},{15,"段位"},{8,"按鍵"},{9,"皮膚"},{10,"音效"},{11,"主題"}})

    -- Only draw rows backed by a native option or file/offset slot.
    rect(813,58,1,662,line)
    rect(814,58,466,662,surface)
    icon("layers",836,78,20,accent)
    text("skin-title","使用中的皮膚",865,80,300,16,ink)
    hit("cycle",190,2,836,111,420,48,field)
    hover(836,111,210,48)
    hover(1046,111,210,48)
    icon("left",848,123,24,accent)
    icon("right",1220,123,24,accent)
    text("skin-name",50,1046,125,332,20,ink,1)
    text("unselected","未選擇",1046,126,332,17,muted,1,function() return not present(50) end)
    rect(836,178,420,1,line)
    icon("tune",836,195,20,accent)
    text("options","自訂選項",865,197,192,16,ink)
    local function atCapacity() return present(109) end
    icon("mouse",1167,196,17,muted,atCapacity)
    text("scroll-help","滾輪瀏覽",1256,198,96,14,muted,2,atCapacity)
    local function noOptions() return not present(100) end
    text("no-options","無自訂選項",1046,328,360,16,muted,1,noOptions)
    for i=0,9 do
        local y=229+46*i
        local function shown() return present(100+i) end
        text("label-"..i,100+i,836,y+11,172,15,light,0,shown)
        hit("option-"..i,220+i,2,1018,y+2,222,36,field,shown)
        hover(1018,y+2,111,36,shown)
        hover(1129,y+2,111,36,shown)
        icon("left",1024,y+11,18,muted,shown)
        icon("right",1216,y+11,18,muted,shown)
        text("value-"..i,110+i,1129,y+11,166,16,ink,1,shown)
    end
    -- Slider input uses the thumb's bottom edge. Both endpoints (252, 678)
    -- map to whole pixels at 480p, 720p, 1080p and 2160p.
    s.slider={{id="scroll",src="ui",x=8,y=8,w=16,h=16,angle=2,range=426,type=7}}
    rect(1252,228,4,450,line,atCapacity)
    place("scroll",1250,228,8,24,accent,atCapacity)
    return s
end

return {header=header,main=main}