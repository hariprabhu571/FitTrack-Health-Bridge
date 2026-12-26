"""Full-frame reset oracle for a genuinely paused guide.

The same pose was captured at fit and reset in both themes and on both the
library and active-workout routes. Android's bitmap resampler introduced
only 1–4/255 RGB rounding after the matrix was changed and restored; the
viewport, alpha, exact foreground bounds and best integer registration
remained identical. Count raw changes for diagnostics, but require every
channel to satisfy an absolute bound plus a stringent total error budget.
No pixels are masked out of the color comparison or silently ignored.
"""

MAX_RGB_QUANTIZATION = 4
# Mean RGB error <= 0.02 intensity levels = one level across 50 channels.
# All four measured Build87 cases were <= 0.0121 with identical geometry;
# a broad one-level color change fails rather than being excused as rounding.
MEAN_RGB_BUDGET_DENOMINATOR = 50


def meaningful_channel_changes(first, other):
    assert len(first) == len(other), "Framebuffer payload dimensions changed"
    return sum(abs(a-b) > MAX_RGB_QUANTIZATION for a,b in zip(first,other))


def _stage_geometry(frame, width, height, bg):
    # Strong-contrast segmentation is for independent geometry/registration,
    # NOT a mask of the full-frame color error test. Contrast > twice the
    # maximum renderer quantization avoids treating AA background speckles
    # as moving geometry.
    cutoff = 2*MAX_RGB_QUANTIZATION
    r,g,b=bg[:3]
    mask=bytes(int(max(abs(x-r),abs(y-g),abs(z-b))>cutoff)
               for x,y,z in zip(frame[0::4],frame[1::4],frame[2::4]))
    assert mask.count(1) >= width*height//100, "No substantial exercise artwork in paused guide"
    rows=[];left=width;right=-1;top=height;bottom=-1
    for y in range(height):
        row=mask[y*width:(y+1)*width]
        rows.append(int.from_bytes(row,"little"))
        x=row.find(b"\x01")
        if x>=0:
            left=min(left,x);right=max(right,row.rfind(b"\x01"))
            top=min(top,y);bottom=y
    assert left<right and top<bottom, "Invalid exercise foreground geometry"
    return (left,top,right,bottom),rows


def _registration_scores(a,b,width,height):
    # Compare the same complete interior for every +/-1 pixel translation.
    # Masks encode geometry only; the full unmasked RGB/alpha test is prior.
    # Use integer bit operations for speed, one 0/1 byte per pixel per row.
    interior=((1<<(8*(width-2)))-1)<<8
    scores={}
    for dx,dy in ((0,0),(-1,-1),(-1,0),(-1,1),(0,-1),(0,1),(1,-1),(1,0),(1,1)):
        total=0
        for y in range(1,height-1):
            row=b[y+dy]
            shifted=row>>(8*dx) if dx>=0 else row<<(-8*dx)
            total+=((a[y]^shifted)&interior).bit_count()
        scores[(dx,dy)]=total
    return scores


def assert_same_paused_fit(fit, reset, width, height):
    """Require the same actual full-frame pose, not merely a 100% label."""
    assert width>2 and height>2
    assert len(fit)==len(reset)==width*height*4,"Raw viewport payload changed"
    assert fit[3::4]==reset[3::4],"Reset altered an alpha channel"
    delta=bytearray(abs(a-b) for a,b in zip(fit,reset))
    max_delta=max(delta);total=sum(delta);raw_changed=len(delta)-delta.count(0)
    rgb_channels=width*height*3
    print("Paused fit/reset full ROI raw changed channels:",raw_changed,"of",len(delta),
          "max absolute:",max_delta,"mean RGB:",total/rgb_channels,flush=True)
    assert max_delta<=MAX_RGB_QUANTIZATION, f"Reset changed a channel by {max_delta}/255; not renderer rounding"
    assert total*MEAN_RGB_BUDGET_DENOMINATOR<=rgb_channels, "Reset aggregate RGB error exceeds 0.02 intensity levels"
    # This full-screen exercise uses a uniform themed stage around the art.
    # The declared geometry cannot pass if a blank/shifted/changed image is
    # substituted. Validate same actual four corner colors, exact strong
    # foreground bounding box and unique zero-pixel registration.
    corners=(0,(width-1)*4,(height-1)*width*4,(height*width-1)*4)
    bg=fit[:4]
    assert all(fit[i:i+4]==reset[i:i+4]==bg for i in corners), "Reset changed the stage/crop/background"
    before,am=_stage_geometry(fit,width,height,bg)
    after,bm=_stage_geometry(reset,width,height,bg)
    assert before==after, f"Reset moved exercise foreground bounds: {before} -> {after}"
    scores=_registration_scores(am,bm,width,height)
    zero=scores[(0,0)]
    nearest=min(v for k,v in scores.items() if k!=(0,0))
    print("Paused fit/reset exact foreground bbox:",before,"zero registration mismatch:",zero,
          "nearest +/-1 shift mismatch:",nearest,flush=True)
    assert zero<nearest, f"Reset shifted or ambiguous foreground registration: {scores}"
    return dict(raw_changed=raw_changed,max_delta=max_delta,mean_rgb=total/rgb_channels,
                foreground=before,zero_registration=zero,nearest_shift=nearest)
